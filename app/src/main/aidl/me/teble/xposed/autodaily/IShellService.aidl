package me.teble.xposed.autodaily;

/**
 * 供与任务守护解耦的一次性 Shizuku 系统设置操作使用。
 */
interface IShellService {
    void destroy() = 16777114;
    boolean setGlobalSetting(String key, String value) = 1;
    String getGlobalSetting(String key) = 2;
}
