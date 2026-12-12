package me.teble.xposed.autodaily;

import android.os.Bundle;

/**
 * 模块应用使用的守护管理接口。
 */
interface IUserService {
    void destroy() = 16777114;
    void exit() = 1;
    boolean isRunning() = 2;
    boolean setGlobalSetting(String key, String value) = 3;
    void reloadConfig() = 4;
    Bundle getDaemonInfo() = 5;
    Bundle getStatus(String packageName) = 6;
    Bundle testWake(String packageName) = 7;
    String getGlobalSetting(String key) = 8;
}
