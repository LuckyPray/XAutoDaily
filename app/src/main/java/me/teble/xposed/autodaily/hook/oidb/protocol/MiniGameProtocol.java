package me.teble.xposed.autodaily.hook.oidb.protocol;

import com.tencent.mobileqq.pb.MessageMicro;
import com.tencent.mobileqq.pb.PBField;
import com.tencent.mobileqq.pb.PBInt32Field;
import com.tencent.mobileqq.pb.PBInt64Field;
import com.tencent.mobileqq.pb.PBRepeatMessageField;
import com.tencent.mobileqq.pb.PBStringField;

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

    public static final class JudgeTimingRsp extends MessageMicro<JudgeTimingRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 16, 26}, new String[]{"ext_info", "next_duration", "instructions"},
                new Object[]{null, 0, null}, JudgeTimingRsp.class);
        public StCommonExt ext_info = new StCommonExt();
        public final PBInt32Field next_duration = PBField.initInt32(0);
        public final PBRepeatMessageField<GuardInstruction> instructions = PBField.initRepeatMessage(GuardInstruction.class);
    }

    public static final class GuardInstruction extends MessageMicro<GuardInstruction> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 18, 26, 34, 40, 50, 66, 74, 80, 90, 98, 104},
                new String[]{"type", "title", "msg", "url", "modal", "data",
                        "rule_name", "rule_family", "logout_time", "instr_trace_id", "btn_text", "report_scene"},
                new Object[]{0, "", "", "", 0, "", "", "", 0L, "", "", 0}, GuardInstruction.class);
        public final PBInt32Field type = PBField.initInt32(0);
        public final PBStringField title = PBField.initString("");
        public final PBStringField msg = PBField.initString("");
        public final PBStringField url = PBField.initString("");
        public final PBInt32Field modal = PBField.initInt32(0);
        public final PBStringField data = PBField.initString("");
        public final PBStringField rule_name = PBField.initString("");
        public final PBStringField rule_family = PBField.initString("");
        public final PBInt64Field logout_time = PBField.initInt64(0L);
        public final PBStringField instr_trace_id = PBField.initString("");
        public final PBStringField btn_text = PBField.initString("");
        public final PBInt32Field report_scene = PBField.initInt32(0);
    }
}
