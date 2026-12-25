/* 详情插槽清单中的位置名称，多个模块可同时贡献同类内容。 */
package com.fongmi.vodplus.module.detail;

public final class DetailSlot {
    private DetailSlot() {}
    public static final String TOOLBAR_ACTIONS = "toolbar.actions";
    public static final String TITLE_ACTIONS = "title.actions";
    public static final String AFTER_TITLE = "title.after";
    public static final String MEDIA_ACTIONS = "media.actions";
    public static final String BEFORE_EPISODES = "episodes.before";
    public static final String AFTER_EPISODES = "episodes.after";
    /** 简介行评论左侧的操作，点击后由宿主打开该路由的底部面板。 */
    public static final String COMMENT_ACTIONS = "comment.actions";
    public static final String DESCRIPTION_ACTIONS = "description.actions";
    public static final String AFTER_DESCRIPTION = "description.after";
    /** 支持在没有站内推荐时直接展示的推荐列表。 */
    public static final String RECOMMENDATIONS = "related.recommendations";
    public static final String RELATED_TABS = "related.tabs";
    public static final String RELATED_ACTIONS = "related.actions";
    public static final String DETAIL_BOTTOM = "detail.bottom";
    public static final String CONTENT = "detail.content";
}
