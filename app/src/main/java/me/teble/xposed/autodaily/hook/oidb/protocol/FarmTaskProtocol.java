package me.teble.xposed.autodaily.hook.oidb.protocol;

import com.tencent.mobileqq.pb.ByteStringMicro;
import com.tencent.mobileqq.pb.MessageMicro;
import com.tencent.mobileqq.pb.PBBytesField;
import com.tencent.mobileqq.pb.PBField;
import com.tencent.mobileqq.pb.PBInt32Field;
import com.tencent.mobileqq.pb.PBInt64Field;
import com.tencent.mobileqq.pb.PBStringField;

public final class FarmTaskProtocol {
    private FarmTaskProtocol() {
    }

    public static final class FastLoginReq extends MessageMicro<FastLoginReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10},
                new String[]{"appid"},
                new Object[]{""}, FastLoginReq.class);
        public final PBStringField appid = PBField.initString("");
    }

    public static final class FastLoginRsp extends MessageMicro<FastLoginRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{26},
                new String[]{"js_code"},
                new Object[]{""}, FastLoginRsp.class);
        public final PBStringField js_code = PBField.initString("");
    }

    public static final class GateMessage extends MessageMicro<GateMessage> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 26}, new String[]{"meta", "body", "token"},
                new Object[]{null, ByteStringMicro.EMPTY, ""}, GateMessage.class);
        public GateMeta meta = new GateMeta();
        public final PBBytesField body = PBField.initBytes(ByteStringMicro.EMPTY);
        public final PBStringField token = PBField.initString("");
    }

    public static final class GateMeta extends MessageMicro<GateMeta> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 24, 32, 40, 48},
                new String[]{"serviceName", "methodName", "messageType", "clientSeq", "serverSeq", "errorCode"},
                new Object[]{"", "", 0, 0L, 0L, 0L}, GateMeta.class);
        public final PBStringField serviceName = PBField.initString("");
        public final PBStringField methodName = PBField.initString("");
        public final PBInt32Field messageType = PBField.initInt32(0);
        public final PBInt64Field clientSeq = PBField.initInt64(0L);
        public final PBInt64Field serverSeq = PBField.initInt64(0L);
        public final PBInt64Field errorCode = PBField.initInt64(0L);
    }

    public static final class PlayerLoginReq extends MessageMicro<PlayerLoginReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 18, 26, 32, 42, 50, 58, 104},
                new String[]{"sharerId", "sharerOpenId", "deviceInfo", "shareCfgId", "sceneId", "reportData", "shareKey", "gameSceneId"},
                new Object[]{0L, "", null, 0L, "", null, "", 0}, PlayerLoginReq.class);
        public final PBInt64Field sharerId = PBField.initInt64(0L);
        public final PBStringField sharerOpenId = PBField.initString("");
        public DeviceInfo deviceInfo = new DeviceInfo();
        public final PBInt64Field shareCfgId = PBField.initInt64(0L);
        public final PBStringField sceneId = PBField.initString("");
        public LoginReportData reportData = new LoginReportData();
        public final PBStringField shareKey = PBField.initString("");
        public final PBInt32Field gameSceneId = PBField.initInt32(0);
    }

    public static final class DeviceInfo extends MessageMicro<DeviceInfo> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 42, 74, 80, 106},
                new String[]{"clientVersion", "sysSoftware", "network", "cpu", "memory", "deviceId"},
                new Object[]{"", "", "", "", 0L, ""}, DeviceInfo.class);
        public final PBStringField clientVersion = PBField.initString("");
        public final PBStringField sysSoftware = PBField.initString("");
        public final PBStringField network = PBField.initString("");
        public final PBStringField cpu = PBField.initString("");
        public final PBInt64Field memory = PBField.initInt64(0L);
        public final PBStringField deviceId = PBField.initString("");
    }

    public static final class LoginReportData extends MessageMicro<LoginReportData> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 26, 34, 42, 48, 58, 66},
                new String[]{"callback", "cdExtendInfo", "clickId", "clueToken", "minigameChannel", "minigamePlatid", "reqId", "trackid"},
                new Object[]{"", "", "", "", "", 0, "", ""}, LoginReportData.class);
        public final PBStringField callback = PBField.initString("");
        public final PBStringField cdExtendInfo = PBField.initString("");
        public final PBStringField clickId = PBField.initString("");
        public final PBStringField clueToken = PBField.initString("");
        public final PBStringField minigameChannel = PBField.initString("");
        public final PBInt32Field minigamePlatid = PBField.initInt32(0);
        public final PBStringField reqId = PBField.initString("");
        public final PBStringField trackid = PBField.initString("");
    }

    public static final class PlayerLoginRsp extends MessageMicro<PlayerLoginRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 16}, new String[]{"basic", "serverTime"}, new Object[]{null, 0L}, PlayerLoginRsp.class);
        public PlayerBasic basic = new PlayerBasic();
        public final PBInt64Field serverTime = PBField.initInt64(0L);
    }

    public static final class PlayerBasic extends MessageMicro<PlayerBasic> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8}, new String[]{"gid"}, new Object[]{0L}, PlayerBasic.class);
        public final PBInt64Field gid = PBField.initInt64(0L);
    }
}
