package com.getjobs.worker.liepin;

import com.microsoft.playwright.ElementHandle;
import com.microsoft.playwright.TimeoutError;
import com.getjobs.application.service.LiepinService;
import com.getjobs.application.entity.LiepinEntity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.WaitForSelectorState;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

// 移除保存页面源码相关的导入
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;

import static com.getjobs.worker.liepin.Locators.*;


/**
 * @author loks666
 * 项目链接: <a href="https://github.com/loks666/get_jobs">https://github.com/loks666/get_jobs</a>
 */
@Slf4j
@Component
@Scope("prototype")
public class Liepin {
    static {
        // 在类加载时就设置日志文件名，确保Logger初始化时能获取到正确的属性
        System.setProperty("log.name", "liepin");
    }

    private final List<String> resultList = new ArrayList<>();
    private boolean monitoringRegistered = false;
    @Setter
    private LiepinConfig config;
    @Getter
    private Date startDate;
    @Setter
    private Page page;
    @Autowired
    private LiepinService liepinService;

    public interface ProgressCallback {
        void onProgress(String message, Integer current, Integer total);
    }

    @Setter
    private ProgressCallback progressCallback;
    @Setter
    private Supplier<Boolean> shouldStopCallback;

    public void prepare() {
        this.startDate = new Date();
        this.resultList.clear();
        contacted.clear();

        // 监控猎聘接口请求与返回，输出被拦截的URL（精确匹配PC搜索相关接口）
        if (page != null && !monitoringRegistered) {
            // 请求拦截日志（仅搜索岗位接口）
            page.onRequest(req -> {
                try {
                    String url = req.url();
                    if (url != null && url.contains("com.liepin.searchfront4c.pc-search-job")
                            && !url.contains("com.liepin.searchfront4c.pc-search-job-cond-init")) {
                        // log.info("[拦截][请求] {}", url);
                    }
                } catch (Exception ignored) {}
            });
            page.onResponse((Response response) -> {
                try {
                    String url = response.url();
                    if (url != null && response.status() == 200 &&
                            url.contains("com.liepin.searchfront4c.pc-search-job") &&
                            !url.contains("com.liepin.searchfront4c.pc-search-job-cond-init")) {
                        log.info("[拦截][响应] {}", url);
                        String contentType = null;
                        try { contentType = response.headers().get("content-type"); } catch (Exception ignored) {}
                        if (contentType == null || contentType.contains("application/json")) {
                            String text = response.text();
                            if (text != null && !text.isEmpty()) {
                                // 尝试解析，若结构不符合则在方法内直接返回
                                parseAndPersistLiepinData(text);
                            }
                        }
                    }
                } catch (Exception e) {
                    log.warn("监控猎聘接口响应时发生错误: {}", e.getMessage());
                }
            });
            monitoringRegistered = true;
        }
    }

    public int execute() {
        if (page == null) {
            throw new IllegalStateException("Liepin.page 未设置");
        }
        if (config == null) {
            throw new IllegalStateException("Liepin.config 未设置");
        }

        // 切换到猎聘标签页前台，确保有头 Chrome 中悬停与点击事件正常分发
        try {
            page.bringToFront();
        } catch (Exception ignored) {}

        // 在开始执行前确保已注册接口监听
        prepare();

        List<String> keywords = config.getKeywords();
        if (keywords == null || keywords.isEmpty()) {
            log.warn("未配置关键词，执行结束");
            return 0;
        }

        for (String keyword : keywords) {
            if (shouldStop()) {
                info("收到停止指令，提前结束关键词循环");
                break;
            }
            try {
                submit(keyword);
            } catch (Exception e) {
                log.warn("猎聘关键词【{}】投递异常，继续下一个关键词: {}", keyword, e.getMessage());
            }
        }
        return resultList.size();
    }

    // ========== 解析接口JSON并保存到数据库 ==========
    private void parseAndPersistLiepinData(String json) {
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(json);
            // 兼容两种结构：data.data.jobCardList 或 data.jobCardList
            JsonNode cardList = root.path("data").path("data").path("jobCardList");
            if (!cardList.isArray()) {
                cardList = root.path("data").path("jobCardList");
            }
            if (!cardList.isArray()) {
                return;
            }
            List<LiepinEntity> batchEntities = new ArrayList<>();
            for (JsonNode item : cardList) {
                JsonNode job = item.path("job");
                JsonNode comp = item.path("comp");
                JsonNode recruiter = item.path("recruiter");

                Long jobId = readLong(job.path("jobId"));
                if (jobId == null) {
                    continue;
                }

                LiepinEntity entity = new LiepinEntity();
                entity.setJobId(jobId);
                entity.setJobTitle(readText(job.path("title")));
                entity.setJobLink(readText(job.path("link")));
                entity.setJobSalaryText(readText(job.path("salary")));
                entity.setJobArea(readText(job.path("dq")));
                entity.setJobEduReq(readText(job.path("requireEduLevel")));
                entity.setJobExpReq(readText(job.path("requireWorkYears")));
                entity.setJobPublishTime(readText(job.path("refreshTime")));

                entity.setCompId(readLong(comp.path("compId")));
                entity.setCompName(readText(comp.path("compName")));
                entity.setCompIndustry(readText(comp.path("compIndustry")));
                entity.setCompScale(readText(comp.path("compScale")));

                entity.setHrId(readText(recruiter.path("recruiterId")));
                entity.setHrName(readText(recruiter.path("recruiterName")));
                entity.setHrTitle(readText(recruiter.path("recruiterTitle")));
                entity.setHrImId(readText(recruiter.path("imId")));

                batchEntities.add(entity);
            }
            // 批量持久化：仅不存在时插入，默认 delivered=0
            try {
                liepinService.insertSnapshotsIfNotExistsBatch(batchEntities);
            } catch (Exception e) {
                log.warn("批量保存猎聘岗位数据失败: {}", e.getMessage());
            }
        } catch (Exception e) {
            log.warn("解析猎聘JSON失败: {}", e.getMessage());
        }
    }

    private String readText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        String v = node.asText();
        return (v == null || v.isEmpty()) ? null : v;
    }

    private Long readLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        try {
            if (node.isNumber()) {
                long v = node.asLong();
                return v == 0 ? null : v;
            }
            if (node.isTextual()) {
                String t = node.asText();
                if (t == null || t.isEmpty()) return null;
                long v = Long.parseLong(t.trim());
                return v == 0 ? null : v;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private boolean shouldStop() {
        return shouldStopCallback != null && Boolean.TRUE.equals(shouldStopCallback.get());
    }

    private void info(String msg) {
        if (progressCallback != null) {
            progressCallback.onProgress(msg, null, null);
        } else {
            log.info(msg);
        }
    }

    private final java.util.Set<String> contacted = new java.util.HashSet<>();

    private void submit(String keyword) {
        // 清洗关键词：去掉前后引号与多余空白
        String key = keyword == null ? "" : keyword.replace("\"", "").trim();
        if (key.isEmpty()) {
            return;
        }
        String encodedKeyword = java.net.URLEncoder.encode(key, java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20");
        page.navigate(getSearchUrl() + "&key=" + encodedKeyword);

        Locator cards = page.locator(JOB_CARDS);
        try {
            cards.first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(15000));
        } catch (TimeoutError e) {
            log.warn("[猎聘] 岗位加载超时，url={}，页面结构诊断: {}", page.url(), diagnosePaginationDom());
            info("【" + key + "】未加载出岗位，跳过该关键词");
            return;
        }
        var seen = new java.util.HashSet<String>();
        int idle = 0;
        for (int batch = 1; batch <= 50 && !shouldStop(); batch++) {
            Locator close = page.locator(SUBSCRIBE_CLOSE_BTN).first();
            if (close.isVisible()) close.click(new Locator.ClickOptions().setTimeout(2000));
            var before = snapshot(cards);
            int start = seen.size(), success = resultList.size(), existing = 0, skipped = 0;
            for (int i = 0; i < before.size(); i++) {
                if (shouldStop()) return;
                if (seen.size() >= 120) {
                    info("已达到单个关键词 120 个岗位上限");
                    return;
                }
                String id = before.get(i);
                if (!seen.add(id)) continue;
                if (contacted.contains(id)) {
                    existing++;
                    continue;
                }
                try {
                    Locator card = cards.nth(i);
                    if (!id.equals(card.evaluate(CARD_KEY))) {
                        seen.remove(id); // 虚拟列表已复用节点，下轮重新定位
                        continue;
                    }
                    if (!contact(card, id)) existing++;
                } catch (TimeoutError e) {
                    skipped++;
                    if (skipped == 1) log.warn("[猎聘] 第{}张卡片未确认详情、聊天入口或聊天窗口，跳过", i + 1);
                    log.debug("猎聘卡片等待超时", e);
                } catch (com.microsoft.playwright.PlaywrightException e) {
                    skipped++;
                    log.warn("[猎聘] 卡片处理失败：{}", e.getMessage());
                }
                if (page.locator(CHAT_HEADER).first().isVisible()) {
                    info("聊天窗口未关闭，停止当前关键词，避免误操作");
                    return;
                }
            }
            if (seen.size() > start) {
                info(String.format("【%s】第%d批：新增岗位%d，确认聊天%d，已沟通%d，未确认%d，累计岗位%d",
                        key, batch, seen.size() - start, resultList.size() - success, existing, skipped, seen.size()));
                idle = 0;
            }
            if (shouldStop()) return;
            // 处理卡片时可能已触发下一批请求，优先消费追加的卡片。
            if (seen.size() > start && snapshot(cards).stream().anyMatch(k -> !seen.contains(k))) continue;
            Locator next = page.locator(PAGINATION_BOX).locator(NEXT_PAGE).first();
            if (next.isVisible()) {
                if (next.isDisabled() || String.valueOf(next.getAttribute("class")).contains("ant-pagination-disabled")) break;
                next.click(new Locator.ClickOptions().setTimeout(3000));
            } else if (cards.count() > 0) {
                cards.last().evaluate("""
                    el => {
                      el.scrollIntoView({block:'end', behavior:'instant'});
                      let p = el.parentElement;
                      while (p && !(p.scrollHeight > p.clientHeight && /auto|scroll/.test(getComputedStyle(p).overflowY)))
                        p = p.parentElement;
                      (p || document.scrollingElement).scrollBy({top: el.offsetHeight || 300, behavior:'instant'});
                    }
                    """);
            }
            try {
                page.waitForCondition(() -> snapshot(cards).stream().anyMatch(k -> !seen.contains(k)),
                        new Page.WaitForConditionOptions().setTimeout(2500));
            } catch (TimeoutError e) {
                if (next.isVisible() || ++idle >= 3) break;
            }
        }
        info("【" + key + "】处理结束，去重后岗位：" + seen.size());
    }

    // jobId 可能超过 JS 安全整数范围，直接从原始属性提取字符串。
    private static final String ID_JS = """
            const jobId = el => {
              const direct = el.getAttribute('data-job-id') || el.getAttribute('data-jobid');
              if (direct && /^\\d+$/.test(direct)) return direct;
              let raw = (el.getAttribute('data-tlg-ext') || '') + ' ' + (el.getAttribute('data-tlg-scm') || '');
              try { raw = decodeURIComponent(raw); } catch {}
              return raw.match(/["']?jobId["']?\\s*[:=]\\s*["']?(\\d+)/i)?.[1];
            };
            const clean = s => (s || '').replace(/\\s+/g,'');
            const key = el => {
              const child = el.querySelector('[data-job-id],[data-jobid],[data-tlg-ext*="jobId"]');
              const id = jobId(el) || (child && jobId(child));
              return id ? 'id:' + id : 'text:' + clean(el.innerText).replace(/聊一聊|继续聊/g,'');
            };
            """;
    private static final String CARD_KEY = "el => {" + ID_JS + "return key(el);}";
    private static final String SNAPSHOT = "els => {" + ID_JS + "return els.map(key);}";

    @SuppressWarnings("unchecked")
    private List<String> snapshot(Locator cards) {
        return (List<String>) cards.evaluateAll(SNAPSHOT);
    }

    // 仅在当前卡片内，或不包含列表的独立详情区域内查找。详情切换期间禁止点击上一个岗位。
    private static final String FIND_CHAT = "([card, expected, selector, panelSelector]) => {" + ID_JS + """
            if (!card.isConnected || key(card) !== expected) return false;
            const lines = card.innerText.split('\\n').map(clean).filter(Boolean);
            const panel = document.querySelector(panelSelector);
            const candidates = [...document.querySelectorAll('button,a,span,div,[role="button"]')]
              .filter(b => b.childElementCount < 4 && !b.matches(':disabled,[aria-disabled="true"]') && b.textContent.length < 24 &&
                /^(聊一聊|继续聊)$/.test(clean(b.textContent)) && b.getClientRects().length &&
                getComputedStyle(b).visibility !== 'hidden');
            for (const b of candidates) {
              if (card.contains(b)) return b;
              if (b.closest(selector)) continue;
              if (panel ? !panel.contains(b) : b.getBoundingClientRect().left < card.getBoundingClientRect().right) continue;
              for (let box = b; box && !box.querySelector(selector); box = box.parentElement) {
                const id = jobId(box);
                if (id && expected.startsWith('id:')) {
                  if ('id:' + id === expected) return b;
                  break;
                }
                if (box !== panel && box.parentElement && !box.parentElement.querySelector(selector)) continue;
                const detail = clean(box.innerText);
                const title = clean(card.querySelector('[class*="jobTitle"],[class*="job-title"],h3')?.innerText)
                    || lines[0];
                const company = clean(card.querySelector('[class*="companyName"],[class*="compName"],[class*="company-name"]')?.innerText)
                    || lines.at(-2);
                if (title && company && company !== title && company.length >= 3 &&
                    detail.includes(title) && detail.includes(company) &&
                    [...document.querySelectorAll(selector)].every(c => key(c) === expected || !(
                      clean(c.innerText).includes(title) && clean(c.innerText).includes(company))))
                  return b;
                if (box === panel) break;
              }
            }
            return false;
            }
            """;

    private boolean contact(Locator card, String id) {
        var options = new Locator.ClickOptions().setTimeout(3000);
        Locator header = page.locator(CHAT_HEADER).first();
        if (header.isVisible()) throw new IllegalStateException("请先关闭已有的猎聘聊天窗口");
        card.hover(new Locator.HoverOptions().setTimeout(2500));
        Locator inline = card.getByText(java.util.regex.Pattern.compile("^\\s*(聊一聊|继续聊)\\s*$")).first();
        var element = card.elementHandle(new Locator.ElementHandleOptions().setTimeout(1500));
        if (!id.equals(element.evaluate(CARD_KEY))) throw new TimeoutError("卡片已切换");
        if (!inline.isVisible()) {
            element.click(new ElementHandle.ClickOptions().setTimeout(3000));
            if (page.locator(DETAIL_READY).count() > 0) {
                page.locator(DETAIL_READY).first().waitFor(new Locator.WaitForOptions().setTimeout(4000));
            }
        }
        var args = List.of(element, id, JOB_CARDS, DETAIL_PANEL);
        var button = page.waitForFunction(FIND_CHAT, args,
                new Page.WaitForFunctionOptions().setPollingInterval(150).setTimeout(3500)).asElement();
        if (shouldStop()) throw new TimeoutError("已停止");
        String label = button.textContent().replaceAll("\\s+", "");
        boolean existing = label.equals("继续聊");
        if (!existing && !label.equals("聊一聊")) throw new TimeoutError("聊天入口已变化");
        if (!existing) {
            button.click(new ElementHandle.ClickOptions().setTimeout(3000));
            header.waitFor(new Locator.WaitForOptions().setTimeout(5000));
            resultList.add(id);
        }
        contacted.add(id);
        if (id.startsWith("id:")) {
            try {
                liepinService.markDelivered(Long.parseLong(id.substring(3)));
            } catch (NumberFormatException e) {
                log.warn("岗位编号超出数据库范围，未更新投递状态");
            }
        }
        if (!existing) {
            page.locator(CHAT_CLOSE).first().click(options);
            header.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN).setTimeout(3000));
        }
        return !existing;
    }

    private String getSearchUrl() {
        String baseUrl = "https://www.liepin.com/zhaopin/?";
        StringBuilder sb = new StringBuilder(baseUrl);
        // 直接拼接参数，参数为空则忽略
        if (config.getCityCode() != null && !config.getCityCode().isEmpty()) {
            sb.append("city=").append(config.getCityCode()).append("&");
            sb.append("dq=").append(config.getCityCode()).append("&");
        }
        if (config.getSalary() != null && !config.getSalary().isEmpty()) {
            sb.append("salary=").append(config.getSalary()).append("&");
        }
        sb.append("currentPage=0");
        return sb.toString();
    }

    /**
     * 分页元素缺失时，收集页面上与分页、职位卡片相关的类名和"下一页"文本位置，
     * 用来判断是猎聘改版还是页面未加载完。
     */
    private String diagnosePaginationDom() {
        try {
            return String.valueOf(page.evaluate("""
                    () => {
                      const out = {};
                      const uniq = arr => Array.from(new Set(arr)).slice(0, 40);
                      const visible = el => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0; };

                      out.title = document.title;
                      out.jobCards = document.querySelectorAll("%s").length;
                      out.paginationLike = uniq(Array.from(document.querySelectorAll('[class*="pagination"], [class*="pager"], [class*="page-"]'))
                        .map(el => (visible(el) ? '' : '(hidden) ') + el.tagName.toLowerCase() + '.' + el.className));
                      out.cardsLike = uniq(Array.from(document.querySelectorAll('[class*="job-card"], [class*="jobCard"], [class*="job-list"], [class*="jobList"]'))
                        .map(el => (visible(el) ? '' : '(hidden) ') + el.tagName.toLowerCase() + '.' + el.className));

                      out.nextText = Array.from(document.querySelectorAll('a, button, li, span'))
                        .filter(el => el.childElementCount === 0 && /下一页|下页|next/i.test((el.textContent || '').trim()))
                        .slice(0, 5)
                        .map(el => el.tagName.toLowerCase() + '.' + el.className + ' | 父: ' + (el.parentElement ? el.parentElement.tagName.toLowerCase() + '.' + el.parentElement.className : ''));

                      out.modalText = uniq(Array.from(document.querySelectorAll('[class*="modal"], [class*="dialog"], [class*="popup"], [class*="captcha"], [class*="verify"]'))
                        .filter(visible).map(el => el.tagName.toLowerCase() + '.' + el.className));

                      out.scroll = { height: document.documentElement.scrollHeight, inner: window.innerHeight };
                      return JSON.stringify(out);
                    }
                    """.formatted(JOB_CARDS)));
        } catch (Exception e) {
            return "诊断失败: " + e;
        }
    }

}
