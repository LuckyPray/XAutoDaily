package me.teble.xposed.autodaily.hook.oidb.protocol;

import com.tencent.mobileqq.pb.ByteStringMicro;
import com.tencent.mobileqq.pb.MessageMicro;
import com.tencent.mobileqq.pb.PBBytesField;
import com.tencent.mobileqq.pb.PBField;
import com.tencent.mobileqq.pb.PBInt64Field;
import com.tencent.mobileqq.pb.PBRepeatMessageField;
import com.tencent.mobileqq.pb.PBStringField;
import com.tencent.mobileqq.pb.PBUInt64Field;

public final class QWebProtocol {
    private QWebProtocol() {
    }

    public static final class Entry extends MessageMicro<Entry> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18},
                new String[]{"key", "value"},
                new Object[]{"", ""}, Entry.class);
        public final PBStringField key = PBField.initString("");
        public final PBStringField value = PBField.initString("");
    }

    public static final class QWebReq extends MessageMicro<QWebReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 18, 26, 34, 42, 82},
                new String[]{"Seq", "qua", "deviceInfo", "busiBuff", "traceid", "Extinfo"},
                new Object[]{0L, "", "", ByteStringMicro.EMPTY, "", null}, QWebReq.class);
        public final PBUInt64Field Seq = PBField.initUInt64(0L);
        public final PBStringField qua = PBField.initString("");
        public final PBStringField deviceInfo = PBField.initString("");
        public final PBBytesField busiBuff = PBField.initBytes(ByteStringMicro.EMPTY);
        public final PBStringField traceid = PBField.initString("");
        public final PBRepeatMessageField<Entry> Extinfo = PBField.initRepeatMessage(Entry.class);
    }

    public static final class QWebRsp extends MessageMicro<QWebRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 16, 26, 34, 42},
                new String[]{"Seq", "retCode", "errMsg", "busiBuff", "Extinfo"},
                new Object[]{0L, 0L, ByteStringMicro.EMPTY, ByteStringMicro.EMPTY, null}, QWebRsp.class);
        public final PBUInt64Field Seq = PBField.initUInt64(0L);
        public final PBInt64Field retCode = PBField.initInt64(0L);
        public final PBBytesField errMsg = PBField.initBytes(ByteStringMicro.EMPTY);
        public final PBBytesField busiBuff = PBField.initBytes(ByteStringMicro.EMPTY);
        public final PBRepeatMessageField<Entry> Extinfo = PBField.initRepeatMessage(Entry.class);
    }
}
