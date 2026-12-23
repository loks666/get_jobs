package com.getjobs.worker.liepin;

import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import java.util.List;

/** 手动运行：使用本机 Chrome，所有网络请求均由本地 HTML 拦截。 */
public class LiepinLayoutSmoke {
    public static void main(String[] args) {
        try (var pw = Playwright.create();
             var browser = pw.chromium().launch(new BrowserType.LaunchOptions().setChannel("chrome"))) {
            var page = browser.newPage();
            page.route("**/*", route -> route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8").setBody(HTML)));
            var worker = new Liepin();
            var config = new LiepinConfig();
            config.setKeywords(List.of("test"));
            worker.setConfig(config);
            worker.setPage(page);
            int count = worker.execute();
            var calls = page.evaluate("window.calls");
            if (count != 3 || !List.of("开发1", "开发2", "开发3").equals(calls)) {
                throw new AssertionError("确认数=" + count + "，实际点击=" + calls);
            }
        }
    }

    private static final String HTML = """
        <style>
          main{display:flex} aside{height:100px;overflow:auto;width:250px}
          .jobCardPcContainer{height:80px} section{margin-left:60px}
        </style>
        <main><aside></aside><section id="search-job-detail"><b data-testid="detail-ready">旧岗位</b> 测试科技
          <button onclick="window.calls.push(document.querySelector('b').innerText);
                           document.querySelector('footer').hidden=false">聊一聊</button>
        </section></main>
        <footer hidden class="__im_basic__header-wrap"><div class="__im_basic__contacts-title">
          <svg onclick="this.closest('footer').hidden=true" width="20" height="20">
            <rect width="20" height="20"/>
          </svg>
        </div></footer>
        <script>
          window.calls=[];
          const list=document.querySelector('aside');
          function add(i) {
            const el=document.createElement('div');
            el.className='jobCardPcContainer';
            el.innerHTML='开发'+i+'<br>测试科技<br>上海';
            // 第四个岗位故意不刷新详情，不能重复点击第三个。
            if (i!==4) el.onclick=()=>setTimeout(()=>document.querySelector('b').innerText='开发'+i,200);
            list.append(el);
          }
          add(1); add(2);
          list.onscroll=()=>{
            list.onscroll=null;
            setTimeout(()=>{add(3);add(2);add(4)},250);
          };
        </script>
        """;
}
