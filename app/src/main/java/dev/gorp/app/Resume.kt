package dev.gorp.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 覆盖安装（应用更新）会直接杀掉进程，前台服务也挡不住。系统装完会发 MY_PACKAGE_REPLACED，
 * 收这个广播就会把进程拉起来，[GoRPApp.onCreate] 里的续跑随之接上；这里什么都不用做。
 * 这个广播在豁免名单里，进程刚起来的几秒内可以开前台服务，通知照常挂上。
 */
class Resume : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
