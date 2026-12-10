package com.libremobileos.sidebar.bean

data class SidebarAppInfo(
    val label: String,
    val packageName: String,
    val activityName: String,
    val userId: Int,
    val isSidebarApp: Boolean = false,
)
