package com.getjobs.worker.liepin;

/**
 * 猎聘网页元素定位器
 * 集中管理所有页面元素的定位表达式
 */
public class Locators {
    // 搜索结果页相关元素（分页与弹窗，兼容猎聘 CSS Modules 新旧类名与 AntD 分页容器）
    public static final String PAGINATION_BOX = "div[class*='listPaginationBox'], .list-pagination-box, ul.ant-pagination";
    // Ant Design v5 中下一页为 li.ant-pagination-next 内的按钮
    public static final String NEXT_PAGE = "li.ant-pagination-next";
    public static final String SUBSCRIBE_CLOSE_BTN = "div[class*='subscribe-close-btn']";

    // 岗位列表容器（用于遍历卡片和定位按钮）
    // 猎聘前端改版：class 由 job-card-pc-container 变为 jobCardPcContainer（同时兼容旧名）
    public static final String JOB_CARDS = "div[class*='jobCardPcContainer'], div[class*='job-card-pc-container']";

    // 登录态 V2 左右分栏改版：右侧职位详情容器与就绪标记
    public static final String DETAIL_PANEL = "#search-job-detail";
    public static final String DETAIL_READY = "#search-job-detail [data-testid='detail-ready']";

    // 聊天相关元素（用于检测聊天窗口并关闭）
    public static final String CHAT_HEADER = ".__im_basic__header-wrap";
    public static final String CHAT_CLOSE = "div.__im_basic__contacts-title svg";
}