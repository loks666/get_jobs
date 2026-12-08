package com.getjobs.worker.boss;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** 岗位详情 → 已沟通确认框 → 聊天页。不在此处输入或发送消息。 */
@Slf4j
final class BossChatNavigator implements AutoCloseable {
    static final String INPUT = "div#chat-input.chat-input[contenteditable='true'], textarea.input-area";
    // 2026-10-21 从真实 Boss 页面 DOM 采集确认：两个沟通入口都可能出现此通知框。
    static final String GREET_CONFIRM = ".greet-boss-dialog:visible .greet-boss-footer a.sure-btn";
    // 先定位可见的“留在此页”，再取同时包含两个按钮的最近共同祖先。
    // 排除 body/html，不能退化为全页面点击同名的岗位按钮。
    static final String STAY = ":text-is('留在此页'):visible";
    static final String CONFIRM_CONTAINER =
            "xpath=ancestor::*[not(self::body or self::html) and .//*[normalize-space(.)='继续沟通']][1]";

    // 弹框检测窗口（毫秒）：点击沟通按钮后在该窗口内检测“已向BOSS发送消息”等确认框。
    // 1 秒在 ARM / 慢网或开启 slowMo 时容易漏检或压榨点击超时，适当放宽到 3 秒。
    static final long CONFIRMATION_DETECT_WINDOW_MS = 3_000L;
    // 检测到确认框后，点击【继续沟通】自身的超时（毫秒），独立于检测窗口剩余时间。
    static final long CONFIRMATION_CLICK_TIMEOUT_MS = 3_000L;

    record Chat(Page page, Locator input, boolean repeat) {}

    private final Page origin;
    private final long confirmationWindowMs;
    private final LongSupplier nanoClock;
    private final List<Page> popups = new ArrayList<>();
    private final Consumer<Page> popupListener = popup -> {
        if (popup != null) {
            popups.add(popup);
        }
    };

    BossChatNavigator(Page origin) {
        this(origin, CONFIRMATION_DETECT_WINDOW_MS, System::nanoTime);
    }

    BossChatNavigator(Page origin, long confirmationWindowMs) {
        this(origin, confirmationWindowMs, System::nanoTime);
    }

    BossChatNavigator(Page origin, long confirmationWindowMs, LongSupplier nanoClock) {
        this.origin = Objects.requireNonNull(origin, "origin");
        this.confirmationWindowMs = Math.max(0L, confirmationWindowMs);
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        origin.onPopup(popupListener);
    }

    Chat open(Locator button, boolean repeat, boolean allowRepeat, Supplier<Boolean> stop, long timeoutMs) {
        Objects.requireNonNull(button, "button");
        if (shouldStop(stop)) return null;
        if (repeat && !allowRepeat) return null;
        if (timeoutMs <= 0L) return null;

        long openStartNanos = nanoClock.getAsLong();
        long totalTimeoutNanos = toNanosSaturated(timeoutMs);
        String entryUrl = safeUrl(origin);
        try {
            button.click(new Locator.ClickOptions().setTimeout(Math.min(timeoutMs, 5_000L)));
        } catch (PlaywrightException navigationError) {
            log.debug("点击岗位按钮时发生页面切换，继续检查聊天入口：{}", navigationError.getMessage());
        }

        // 弹框只在点击后的检测窗口内查找；聊天页面加载及确认按钮点击受总超时约束。
        long detectStartNanos = nanoClock.getAsLong();
        long confirmationWindowNanos = toNanosSaturated(confirmationWindowMs);
        Page confirmationPage = null;
        String confirmationUrl = null;
        boolean confirmed = false;

        while (remainingNanos(openStartNanos, totalTimeoutNanos) > 0L) {
            if (shouldStop(stop)) return null;
            for (Page candidate : candidatePages()) {
                if (candidate.isClosed()) continue;
                try {
                    if (!confirmed && remainingNanos(detectStartNanos, confirmationWindowNanos) > 0L) {
                        Locator confirmation = findConfirmation(candidate);
                        if (confirmation != null) {
                            long remainingTotalMs = remainingNanos(openStartNanos, totalTimeoutNanos) / 1_000_000L;
                            if (remainingTotalMs <= 0L) return null;
                            confirmationPage = candidate;
                            confirmationUrl = safeUrl(candidate);
                            // “已向BOSS发送消息”也是首次打招呼的结果通知，不能据此改成旧会话。
                            // 每次只点击一次；弹框仍在或跳转未完成时继续等待，不能发送。
                            confirmed = true;
                            long clickTimeoutMs = Math.min(remainingTotalMs, CONFIRMATION_CLICK_TIMEOUT_MS);
                            if (!clickConfirmation(candidate, confirmation, confirmationUrl, clickTimeoutMs)) {
                                return null;
                            }
                            continue;
                        }
                    }
                    if (isWaitingForNavigation(candidate, confirmationPage, confirmationUrl, confirmed, repeat, entryUrl)) {
                        continue;
                    }
                    Locator input = findReadyChatInput(candidate);
                    if (input != null) {
                        return new Chat(candidate, input, repeat);
                    }
                } catch (PlaywrightException navigationError) {
                    log.debug("聊天页正在切换，继续等待：{}", navigationError.getMessage());
                }
            }
            if (!pumpEvents()) return null;
        }
        log.warn("等待聊天页超时，未发送消息；请检查是否存在未识别的弹框");
        return null;
    }

    private List<Page> candidatePages() {
        List<Page> candidates = new ArrayList<>(popups);
        if (candidates.stream().allMatch(Page::isClosed)) {
            candidates.add(origin);
        }
        return candidates;
    }

    private boolean clickConfirmation(Page candidate, Locator confirmation, String confirmationUrl, long clickTimeoutMs) {
        int popupCountBeforeClick = popups.size();
        try {
            confirmation.click(new Locator.ClickOptions().setTimeout(clickTimeoutMs));
            log.info("已点击已沟通确认框内的【继续沟通】，等待聊天页跳转");
            return true;
        } catch (PlaywrightException clickError) {
            if (hasNavigatedAfterClick(candidate, confirmationUrl, popupCountBeforeClick)) {
                log.debug("点击确认框时已触发页面切换，继续等待聊天页：{}", clickError.getMessage());
                return true;
            }
            log.warn("弹框确认点击失败（超时={}ms），跳过当前岗位：{}", clickTimeoutMs, clickError.getMessage());
            return false;
        }
    }

    private boolean hasNavigatedAfterClick(Page candidate, String confirmationUrl, int popupCountBeforeClick) {
        if (candidate.isClosed()) {
            return true;
        }
        String currentUrl = safeUrl(candidate);
        if (confirmationUrl != null && currentUrl != null && !confirmationUrl.equals(currentUrl)) {
            return true;
        }
        return hasNewOpenPopupSince(popupCountBeforeClick, candidate);
    }

    private boolean hasNewOpenPopupSince(int popupCountBeforeClick, Page candidate) {
        for (int i = popupCountBeforeClick; i < popups.size(); i++) {
            Page popup = popups.get(i);
            if (popup != null && popup != candidate && !popup.isClosed()) {
                return true;
            }
        }
        return false;
    }

    private boolean isWaitingForNavigation(
            Page candidate,
            Page confirmationPage,
            String confirmationUrl,
            boolean confirmed,
            boolean repeat,
            String entryUrl) {
        boolean checkConfirmation = confirmed && candidate == confirmationPage;
        boolean checkRepeatOrigin = repeat && candidate == origin;
        if (!checkConfirmation && !checkRepeatOrigin) {
            return false;
        }
        String currentUrl = candidate.url();
        if (checkConfirmation && Objects.equals(confirmationUrl, currentUrl)) {
            return true;
        }
        return checkRepeatOrigin && Objects.equals(entryUrl, currentUrl);
    }

    private Locator findReadyChatInput(Page candidate) {
        // 每轮新建定位器，避免导航后继续使用旧 frame 的输入框。
        Locator input = candidate.locator(INPUT).first();
        return input.isVisible() && input.isEditable(new Locator.IsEditableOptions().setTimeout(500))
                ? input : null;
    }

    private boolean pumpEvents() {
        Page pump = !origin.isClosed()
                ? origin
                : popups.stream().filter(p -> !p.isClosed()).findFirst().orElse(null);
        if (pump == null) {
            return false;
        }
        try {
            pump.waitForTimeout(100);
        } catch (PlaywrightException navigationError) {
            log.debug("等待聊天页时页面已切换：{}", navigationError.getMessage());
        }
        return true;
    }

    private Locator findConfirmation(Page page) {
        Locator greetConfirm = page.locator(GREET_CONFIRM);
        if (greetConfirm.count() == 1 && greetConfirm.isVisible()) {
            String text = greetConfirm.textContent();
            if (text != null && "继续沟通".equals(text.trim())) {
                return greetConfirm;
            }
        }
        Locator stays = page.locator(STAY);
        for (int i = 0; i < stays.count(); i++) {
            Locator container = stays.nth(i).locator(CONFIRM_CONTAINER);
            Locator confirm = container.getByText("继续沟通", new Locator.GetByTextOptions().setExact(true));
            if (confirm.count() == 1 && confirm.isVisible()) return confirm;
        }
        return null;
    }

    private long remainingNanos(long startNanos, long durationNanos) {
        long elapsed = Math.max(0L, nanoClock.getAsLong() - startNanos);
        return durationNanos - elapsed;
    }

    private static long toNanosSaturated(long millis) {
        return TimeUnit.MILLISECONDS.toNanos(Math.max(0L, millis));
    }

    private static boolean shouldStop(Supplier<Boolean> stop) {
        return stop != null && Boolean.TRUE.equals(stop.get());
    }

    private String safeUrl(Page page) {
        try {
            return page.url();
        } catch (PlaywrightException ignored) {
            return null;
        }
    }

    @Override
    public void close() {
        try {
            origin.offPopup(popupListener);
        } catch (PlaywrightException error) {
            log.debug("移除弹窗监听器失败：{}", error.getMessage());
        }
        // 只清理由当前岗位点击产生的新窗口，不影响其他招聘平台标签页。
        for (Page popup : new ArrayList<>(popups)) {
            closePage(popup);
        }
        closePage(origin);
    }

    private void closePage(Page page) {
        if (page == null) return;
        try {
            if (!page.isClosed()) {
                page.close(new Page.CloseOptions().setRunBeforeUnload(false));
            }
        } catch (PlaywrightException error) {
            log.debug("关闭本轮聊天页失败：{}", error.getMessage());
        }
    }
}
