package com.getjobs.worker.boss;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BossChatNavigatorTest {

    @Test
    void confirmationClickGetsFullTimeoutEvenNearDetectionWindowEnd() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        Locator input = mock(Locator.class);

        AtomicLong fakeNanos = new AtomicLong(1_000_000_000L);
        long startNanos = fakeNanos.get();
        AtomicReference<String> currentUrl = new AtomicReference<>("https://www.zhipin.com/job_detail/1.html");
        AtomicBoolean dialogVisible = new AtomicBoolean(false);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenAnswer(inv -> currentUrl.get());
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);
        when(origin.locator(BossChatNavigator.INPUT)).thenReturn(input);
        when(input.first()).thenReturn(input);

        // Dialog appears at virtual t=90ms inside a 100ms detection window (only 10ms left in detect window)
        when(greetConfirm.count()).thenAnswer(inv -> {
            if (!dialogVisible.get() && (fakeNanos.get() - startNanos) >= TimeUnit.MILLISECONDS.toNanos(90L)) {
                dialogVisible.set(true);
            }
            return dialogVisible.get() ? 1 : 0;
        });
        when(greetConfirm.isVisible()).thenAnswer(inv -> dialogVisible.get());
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            dialogVisible.set(false);
            currentUrl.set("https://www.zhipin.com/web/geek/chat?id=1");
            return null;
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        when(input.isVisible()).thenAnswer(inv -> currentUrl.get().contains("/web/geek/chat"));
        when(input.isEditable(any(Locator.IsEditableOptions.class))).thenReturn(true);

        doAnswer(inv -> {
            fakeNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(45L));
            return null;
        }).when(origin).waitForTimeout(100);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 100L, fakeNanos::get)) {
            BossChatNavigator.Chat chat = navigator.open(jobBtn, false, true, null, 5_000L);
            assertNotNull(chat);
            assertSame(origin, chat.page());
            assertFalse(chat.repeat());
        }

        ArgumentCaptor<Locator.ClickOptions> clickOptions = ArgumentCaptor.forClass(Locator.ClickOptions.class);
        verify(greetConfirm).click(clickOptions.capture());
        assertEquals((double) BossChatNavigator.CONFIRMATION_CLICK_TIMEOUT_MS, clickOptions.getValue().timeout);
    }

    @Test
    void confirmationClickTimeoutClampsToRemainingTotalTimeout() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        Locator input = mock(Locator.class);

        AtomicLong fakeNanos = new AtomicLong(5_000_000_000L);
        long startNanos = fakeNanos.get();
        AtomicReference<String> currentUrl = new AtomicReference<>("https://www.zhipin.com/job_detail/10.html");
        AtomicBoolean dialogVisible = new AtomicBoolean(false);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenAnswer(inv -> currentUrl.get());
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);
        when(origin.locator(BossChatNavigator.INPUT)).thenReturn(input);
        when(input.first()).thenReturn(input);

        // Dialog appears at t=600ms with total timeout 1000ms -> remaining total is 400ms (< 3000ms cap)
        when(greetConfirm.count()).thenAnswer(inv -> {
            if (!dialogVisible.get() && (fakeNanos.get() - startNanos) >= TimeUnit.MILLISECONDS.toNanos(600L)) {
                dialogVisible.set(true);
            }
            return dialogVisible.get() ? 1 : 0;
        });
        when(greetConfirm.isVisible()).thenAnswer(inv -> dialogVisible.get());
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            dialogVisible.set(false);
            currentUrl.set("https://www.zhipin.com/web/geek/chat?id=10");
            return null;
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        when(input.isVisible()).thenAnswer(inv -> currentUrl.get().contains("/web/geek/chat"));
        when(input.isEditable(any(Locator.IsEditableOptions.class))).thenReturn(true);

        doAnswer(inv -> {
            fakeNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(300L));
            return null;
        }).when(origin).waitForTimeout(100);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            BossChatNavigator.Chat chat = navigator.open(jobBtn, false, true, null, 1_000L);
            assertNotNull(chat);
        }

        ArgumentCaptor<Locator.ClickOptions> clickOptions = ArgumentCaptor.forClass(Locator.ClickOptions.class);
        verify(greetConfirm).click(clickOptions.capture());
        assertEquals(400.0, clickOptions.getValue().timeout);
    }

    @Test
    void largeTimeoutsAndNanoClockWraparoundDoNotOverflow() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        Locator input = mock(Locator.class);

        // Start right before Long.MAX_VALUE so subsequent ticks wrap around to negative values
        AtomicLong fakeNanos = new AtomicLong(Long.MAX_VALUE - 500_000L);
        AtomicReference<String> currentUrl = new AtomicReference<>("https://www.zhipin.com/job_detail/11.html");
        AtomicBoolean dialogVisible = new AtomicBoolean(false);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenAnswer(inv -> currentUrl.get());
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);
        when(origin.locator(BossChatNavigator.INPUT)).thenReturn(input);
        when(input.first()).thenReturn(input);

        when(greetConfirm.count()).thenAnswer(inv -> dialogVisible.get() ? 1 : 0);
        when(greetConfirm.isVisible()).thenAnswer(inv -> dialogVisible.get());
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            dialogVisible.set(false);
            currentUrl.set("https://www.zhipin.com/web/geek/chat?id=11");
            return null;
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        when(input.isVisible()).thenAnswer(inv -> currentUrl.get().contains("/web/geek/chat"));
        when(input.isEditable(any(Locator.IsEditableOptions.class))).thenReturn(true);

        doAnswer(inv -> {
            fakeNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(100L));
            dialogVisible.set(true);
            return null;
        }).when(origin).waitForTimeout(100);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, Long.MAX_VALUE, fakeNanos::get)) {
            BossChatNavigator.Chat chat = navigator.open(jobBtn, false, true, null, Long.MAX_VALUE);
            assertNotNull(chat);
            assertSame(origin, chat.page());
        }

        ArgumentCaptor<Locator.ClickOptions> clickOptions = ArgumentCaptor.forClass(Locator.ClickOptions.class);
        verify(greetConfirm).click(clickOptions.capture());
        assertEquals((double) BossChatNavigator.CONFIRMATION_CLICK_TIMEOUT_MS, clickOptions.getValue().timeout);
    }

    @Test
    void continuesWaitingWhenClickThrowsAfterNavigationAlreadyStarted() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        Locator input = mock(Locator.class);

        AtomicLong fakeNanos = new AtomicLong(0L);
        AtomicReference<String> currentUrl = new AtomicReference<>("https://www.zhipin.com/job_detail/2.html");

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenAnswer(inv -> currentUrl.get());
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);
        when(origin.locator(BossChatNavigator.INPUT)).thenReturn(input);
        when(input.first()).thenReturn(input);

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            currentUrl.set("https://www.zhipin.com/web/geek/chat?id=2");
            throw new PlaywrightException("Execution context was destroyed, most likely because of a navigation");
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        when(input.isVisible()).thenAnswer(inv -> currentUrl.get().contains("/web/geek/chat"));
        when(input.isEditable(any(Locator.IsEditableOptions.class))).thenReturn(true);

        doAnswer(inv -> {
            fakeNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(100L));
            return null;
        }).when(origin).waitForTimeout(100);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            BossChatNavigator.Chat chat = navigator.open(jobBtn, false, true, null, 3_000L);
            assertNotNull(chat);
            assertSame(origin, chat.page());
        }
    }

    @Test
    void continuesWaitingWhenClickThrowsAfterOpeningNewPopup() {
        Page origin = mock(Page.class);
        Page chatPopup = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        Locator chatInput = mock(Locator.class);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<Page>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);
        doNothing().when(origin).onPopup(listenerCaptor.capture());

        AtomicLong fakeNanos = new AtomicLong(0L);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenReturn("https://www.zhipin.com/job_detail/20.html");
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            listenerCaptor.getValue().accept(chatPopup);
            throw new PlaywrightException("Target navigated while clicking");
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        when(chatPopup.isClosed()).thenReturn(false);
        when(chatPopup.url()).thenReturn("https://www.zhipin.com/web/geek/chat?id=20");
        when(chatPopup.locator(BossChatNavigator.INPUT)).thenReturn(chatInput);
        when(chatInput.first()).thenReturn(chatInput);
        when(chatInput.isVisible()).thenReturn(true);
        when(chatInput.isEditable(any(Locator.IsEditableOptions.class))).thenReturn(true);

        doAnswer(inv -> {
            fakeNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(100L));
            return null;
        }).when(origin).waitForTimeout(100);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            BossChatNavigator.Chat chat = navigator.open(jobBtn, false, true, null, 3_000L);
            assertNotNull(chat);
            assertSame(chatPopup, chat.page());
        }
    }

    @Test
    void returnsNullWhenConfirmationClickFailsWithoutNavigation() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        AtomicLong fakeNanos = new AtomicLong(0L);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenReturn("https://www.zhipin.com/job_detail/3.html");
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doThrow(new PlaywrightException("Timeout exceeded"))
                .when(greetConfirm).click(any(Locator.ClickOptions.class));

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            assertNull(navigator.open(jobBtn, false, true, null, 3_000L));
        }
        verify(origin, never()).waitForTimeout(anyDouble());
    }

    @Test
    void returnsNullWhenConfirmationClickFailsAndUrlReadThrows() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        AtomicLong fakeNanos = new AtomicLong(0L);
        AtomicBoolean clickFailed = new AtomicBoolean(false);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenAnswer(inv -> {
            if (clickFailed.get()) {
                throw new PlaywrightException("Transient CDP error");
            }
            return "https://www.zhipin.com/job_detail/4.html";
        });
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            clickFailed.set(true);
            throw new PlaywrightException("Timeout exceeded");
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            assertNull(navigator.open(jobBtn, false, true, null, 3_000L));
        }
        verify(origin, never()).waitForTimeout(anyDouble());
    }

    @Test
    void returnsNullWhenConfirmationClickFailsWithNullConfirmationUrl() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        AtomicLong fakeNanos = new AtomicLong(0L);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenReturn(null);
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doThrow(new PlaywrightException("Timeout exceeded"))
                .when(greetConfirm).click(any(Locator.ClickOptions.class));

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            assertNull(navigator.open(jobBtn, false, true, null, 3_000L));
        }
        verify(origin, never()).waitForTimeout(anyDouble());
    }

    @Test
    void returnsNullWhenConfirmationClickFailsWithOnlyPreExistingPopupOpen() {
        Page origin = mock(Page.class);
        Page popup1 = mock(Page.class);
        Page popup2 = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<Page>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);
        doNothing().when(origin).onPopup(listenerCaptor.capture());

        AtomicLong fakeNanos = new AtomicLong(0L);
        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenReturn("https://www.zhipin.com/job_detail/5.html");

        doAnswer(inv -> {
            // Both popups already exist before confirmation.click() is attempted on popup1
            listenerCaptor.getValue().accept(popup1);
            listenerCaptor.getValue().accept(popup2);
            return null;
        }).when(jobBtn).click(any(Locator.ClickOptions.class));

        when(popup1.isClosed()).thenReturn(false);
        when(popup1.url()).thenReturn("https://www.zhipin.com/job_detail/5-popup.html");
        when(popup1.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(popup1.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);

        when(popup2.isClosed()).thenReturn(false);
        when(popup2.url()).thenReturn("https://www.zhipin.com/other.html");

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doThrow(new PlaywrightException("Timeout exceeded"))
                .when(greetConfirm).click(any(Locator.ClickOptions.class));

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            assertNull(navigator.open(jobBtn, false, true, null, 3_000L));
        }
        verify(origin, never()).waitForTimeout(anyDouble());
    }

    @Test
    void closeUsesRunBeforeUnloadFalseDefensiveCopyAndContinuesAfterErrors() {
        Page origin = mock(Page.class);
        Page popup1 = mock(Page.class);
        Page popup2 = mock(Page.class);
        Page latePopup = mock(Page.class);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<Page>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);
        doNothing().when(origin).onPopup(listenerCaptor.capture());
        doThrow(new PlaywrightException("Target closed")).when(origin).offPopup(any());

        when(popup1.isClosed()).thenReturn(false);
        doAnswer(inv -> {
            // Simulate a popup event firing during close() when offPopup failed
            listenerCaptor.getValue().accept(latePopup);
            throw new PlaywrightException("Close failed");
        }).when(popup1).close(any(Page.CloseOptions.class));
        when(popup2.isClosed()).thenReturn(false);
        when(origin.isClosed()).thenReturn(false);

        BossChatNavigator navigator = new BossChatNavigator(origin);
        listenerCaptor.getValue().accept(popup1);
        listenerCaptor.getValue().accept(popup2);

        assertDoesNotThrow(navigator::close);

        ArgumentCaptor<Page.CloseOptions> closeOpts = ArgumentCaptor.forClass(Page.CloseOptions.class);
        verify(popup1).close(any(Page.CloseOptions.class));
        verify(popup2).close(closeOpts.capture());
        verify(origin).close(any(Page.CloseOptions.class));
        assertEquals(Boolean.FALSE, closeOpts.getValue().runBeforeUnload);
    }

    @Test
    void returnsNullWithoutClickingWhenTimeoutIsNonPositive() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        AtomicLong fakeNanos = new AtomicLong(0L);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L, fakeNanos::get)) {
            assertNull(navigator.open(jobBtn, false, true, null, 0L));
            assertNull(navigator.open(jobBtn, false, true, null, -500L));
        }
        verify(jobBtn, never()).click(any(Locator.ClickOptions.class));
        verify(origin, never()).waitForTimeout(anyDouble());
    }

    @Test
    void rejectsNullOriginNanoClockAndButton() {
        NullPointerException originError = assertThrows(NullPointerException.class,
                () -> new BossChatNavigator(null));
        assertEquals("origin", originError.getMessage());

        Page origin = mock(Page.class);
        NullPointerException clockError = assertThrows(NullPointerException.class,
                () -> new BossChatNavigator(origin, 1_000L, null));
        assertEquals("nanoClock", clockError.getMessage());

        try (BossChatNavigator navigator = new BossChatNavigator(origin)) {
            NullPointerException buttonError = assertThrows(NullPointerException.class,
                    () -> navigator.open(null, false, true, null, 1_000L));
            assertEquals("button", buttonError.getMessage());
        }
    }
}
