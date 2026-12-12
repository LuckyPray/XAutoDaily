package me.teble.xposed.autodaily;

import android.os.Bundle;
import android.os.IBinder;

/**
 * 绑定到已验证宿主主进程的受限会话接口。
 */
interface IHostSession {
    boolean attach(IBinder clientToken, int protocolVersion);
    void ready();
    Bundle beginRun(String runId);
    boolean heartbeat(String runId);
    void finishRun(String runId);
    void publishSchedule(long nextAt);
    void disconnect();
}
