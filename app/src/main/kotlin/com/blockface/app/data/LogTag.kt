package com.blockface.app.data

/**
 * data 包里打日志用的 tag。整个包共用这一个：同包的不同文件里各写一个同名的顶层常量会冲突
 * （private 的和包内可见的也不行），所以放在单独的文件里。
 */
internal const val TAG = "BLOCK_FACE"
