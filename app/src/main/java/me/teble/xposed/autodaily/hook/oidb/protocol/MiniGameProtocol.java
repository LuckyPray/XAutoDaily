package me.teble.xposed.autodaily.hook.oidb.protocol;

import com.tencent.mobileqq.pb.ByteStringMicro;
import com.tencent.mobileqq.pb.MessageMicro;
import com.tencent.mobileqq.pb.PBBytesField;
import com.tencent.mobileqq.pb.PBField;
import com.tencent.mobileqq.pb.PBInt32Field;
import com.tencent.mobileqq.pb.PBInt64Field;
import com.tencent.mobileqq.pb.PBRepeatMessageField;
import com.tencent.mobileqq.pb.PBStringField;
import com.tencent.mobileqq.pb.PBUInt64Field;

public final class MiniGameProtocol {
    private MiniGameProtocol() {
    }

    public static final class Entry extends MessageMicro<Entry> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18}, new String[]{"key", "value"}, new Object[]{"", ""}, Entry.class);
        public final PBStringField key = PBField.initString("");
        public final PBStringField value = PBField.initString("");
    }

    public static final class StCommonExt extends MessageMicro<StCommonExt> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18}, new String[]{"mapInfo", "attachInfo"}, new Object[]{null, ""}, StCommonExt.class);
        public final PBRepeatMessageField<Entry> mapInfo = PBField.initRepeatMessage(Entry.class);
        public final PBStringField attachInfo = PBField.initString("");
    }

    // 通用响应包，busiBuff 中保存另行编码的业务响应 PB。
    public static final class StQWebRsp extends MessageMicro<StQWebRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 16, 26, 34, 42}, new String[]{"Seq", "retCode", "errMsg", "busiBuff", "Extinfo"},
                new Object[]{0L, 0L, ByteStringMicro.EMPTY, ByteStringMicro.EMPTY, null}, StQWebRsp.class);
        public final PBUInt64Field Seq = PBField.initUInt64(0);
        // 通用业务返回码，0 表示成功，仍可能同时返回客户端控制指令。
        public final PBInt64Field retCode = PBField.initInt64(0);
        public final PBBytesField errMsg = PBField.initBytes(ByteStringMicro.EMPTY);
        // JudgeTiming 接口中，此字段需要按 JudgeTimingRsp 继续解析。
        public final PBBytesField busiBuff = PBField.initBytes(ByteStringMicro.EMPTY);
        public final PBRepeatMessageField<Entry> Extinfo = PBField.initRepeatMessage(Entry.class);
    }

    public static final class JudgeTimingReq extends MessageMicro<JudgeTimingReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 24, 32, 40, 50},
                new String[]{"ext_info", "appid", "fact_type", "duration", "total_time", "host_scene"},
                new Object[]{null, "", 0, 0, 0, ""}, JudgeTimingReq.class);
        public StCommonExt ext_info = new StCommonExt();
        public final PBStringField appid = PBField.initString("");
        public final PBInt32Field fact_type = PBField.initInt32(0);
        public final PBInt32Field duration = PBField.initInt32(0);
        public final PBInt32Field total_time = PBField.initInt32(0);
        public final PBStringField host_scene = PBField.initString("");
    }

    // 计时业务响应，位于 StQWebRsp.busiBuff 中。
    public static final class JudgeTimingRsp extends MessageMicro<JudgeTimingRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 16, 26}, new String[]{"ext_info", "next_duration", "instructions"},
                new Object[]{null, 0, null}, JudgeTimingRsp.class);
        public StCommonExt ext_info = new StCommonExt();
        // 服务端建议的下一次计时间隔，单位为秒，宿主还会应用自身的调度规则。
        public final PBInt32Field next_duration = PBField.initInt32(0);
        // 需要客户端处理的成长守护指令列表，可为空；不表示等级任务完成状态。
        public final PBRepeatMessageField<GuardInstruction> instructions = PBField.initRepeatMessage(GuardInstruction.class);
    }

    // 小游戏成长守护控制指令，以下动作含义依据 QQ 9.3.80 宿主处理链核对。
    public static final class GuardInstruction extends MessageMicro<GuardInstruction> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 18, 26, 34, 40, 50, 66, 74, 80, 90, 98, 104},
                new String[]{"type", "title", "msg", "url", "modal", "data",
                        "rule_name", "rule_family", "logout_time", "instr_trace_id", "btn_text", "report_scene"},
                new Object[]{0, "", "", "", 0, "", "", "", 0L, "", "", 0}, GuardInstruction.class);
        // 1：弹窗；2：有 URL 则跳转，否则弹窗；3：执行退出相关操作。
        public final PBInt32Field type = PBField.initInt32(0);
        // 弹窗标题。
        public final PBStringField title = PBField.initString("");
        // 弹窗正文，可用于了解服务端要求处理的具体原因。
        public final PBStringField msg = PBField.initString("");
        // 跳转地址，宿主通过 QQBrowserActivity 打开非空 URL。
        public final PBStringField url = PBField.initString("");
        // 弹窗分支为 1 时停止后续计时，用户确认后关闭小游戏 Activity。
        public final PBInt32Field modal = PBField.initInt32(0);
        // 附加数据，该宿主样本的指令执行分支未直接使用。
        public final PBStringField data = PBField.initString("");
        // 命中规则名称，执行后传入 ReportExecute 上报。
        public final PBStringField rule_name = PBField.initString("");
        // 规则分类，该宿主样本仅保存到指令对象，未用于动作判断。
        public final PBStringField rule_family = PBField.initString("");
        // 退出时间字段；该宿主样本未据此调度退出，跳转/退出分支使用固定 3 秒延迟。
        public final PBInt64Field logout_time = PBField.initInt64(0L);
        // 指令追踪标识，用于 ReportExecute 关联本次执行与原指令。
        public final PBStringField instr_trace_id = PBField.initString("");
        // 弹窗按钮文字。
        public final PBStringField btn_text = PBField.initString("");
        // 页面统计场景：1 实名认证，2 游戏时间提示，3 适度游戏提示，5 疑似未成年人实名认证。
        public final PBInt32Field report_scene = PBField.initInt32(0);
    }
}
