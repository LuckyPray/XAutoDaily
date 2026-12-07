package me.teble.xposed.autodaily.hook.oidb.protocol;

import com.tencent.mobileqq.pb.ByteStringMicro;
import com.tencent.mobileqq.pb.MessageMicro;
import com.tencent.mobileqq.pb.PBBoolField;
import com.tencent.mobileqq.pb.PBBytesField;
import com.tencent.mobileqq.pb.PBField;
import com.tencent.mobileqq.pb.PBInt32Field;
import com.tencent.mobileqq.pb.PBInt64Field;
import com.tencent.mobileqq.pb.PBRepeatMessageField;
import com.tencent.mobileqq.pb.PBStringField;

public final class FriendFeedProtocol {
    private FriendFeedProtocol() {
    }

    public static final class GetFriendFeedsReq extends MessageMicro<GetFriendFeedsReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{40, 88, 96, 120},
                new String[]{"haveRecommendFeed", "feedsMod", "splitMod", "directType"},
                new Object[]{false, 0, 0, 0}, GetFriendFeedsReq.class);
        public final PBBoolField haveRecommendFeed = PBField.initBool(false);
        public final PBInt32Field feedsMod = PBField.initInt32(0);
        public final PBInt32Field splitMod = PBField.initInt32(0);
        public final PBInt32Field directType = PBField.initInt32(0);
    }

    public static final class FeedListRsp extends MessageMicro<FeedListRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{18},
                new String[]{"feeds"},
                new Object[]{null}, FeedListRsp.class);
        public final PBRepeatMessageField<FeedEnvelope> feeds = PBField.initRepeatMessage(FeedEnvelope.class);
    }

    public static final class FeedEnvelope extends MessageMicro<FeedEnvelope> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10},
                new String[]{"feed"},
                new Object[]{null}, FeedEnvelope.class);
        public Feed feed = new Feed();
    }

    public static final class Feed extends MessageMicro<Feed> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 234, 258},
                new String[]{"common", "report", "transfer"},
                new Object[]{null, null, ByteStringMicro.EMPTY}, Feed.class);
        public CellCommon common = new CellCommon();
        public CellReport report = new CellReport();
        public final PBBytesField transfer = PBField.initBytes(ByteStringMicro.EMPTY);
    }

    public static final class CellCommon extends MessageMicro<CellCommon> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{122},
                new String[]{"unionId"},
                new Object[]{ByteStringMicro.EMPTY}, CellCommon.class);
        public final PBBytesField unionId = PBField.initBytes(ByteStringMicro.EMPTY);
    }

    public static final class UnionId extends MessageMicro<UnionId> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10},
                new String[]{"key"},
                new Object[]{""}, UnionId.class);
        public final PBStringField key = PBField.initString("");
    }

    public static final class CellReport extends MessageMicro<CellReport> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{26},
                new String[]{"cookies"},
                new Object[]{null}, CellReport.class);
        public final PBRepeatMessageField<FeedCookie> cookies = PBField.initRepeatMessage(FeedCookie.class);
    }

    public static final class FeedCookie extends MessageMicro<FeedCookie> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{18, 24},
                new String[]{"value", "key"},
                new Object[]{"", 0}, FeedCookie.class);
        public final PBStringField value = PBField.initString("");
        public final PBInt32Field key = PBField.initInt32(0);
    }

    public static final class VisitReq extends MessageMicro<VisitReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{18},
                new String[]{"records"},
                new Object[]{null}, VisitReq.class);
        public final PBRepeatMessageField<VisitRecord> records = PBField.initRepeatMessage(VisitRecord.class);
    }

    public static final class VisitRecord extends MessageMicro<VisitRecord> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{18, 24, 34, 40, 48, 64, 74},
                new String[]{"unionId", "time", "transfer", "eventType", "pageType", "position", "cookies"},
                new Object[]{ByteStringMicro.EMPTY, 0L, ByteStringMicro.EMPTY, 0, 0, 0, null}, VisitRecord.class);
        public final PBBytesField unionId = PBField.initBytes(ByteStringMicro.EMPTY);
        public final PBInt64Field time = PBField.initInt64(0L);
        public final PBBytesField transfer = PBField.initBytes(ByteStringMicro.EMPTY);
        public final PBInt32Field eventType = PBField.initInt32(0);
        public final PBInt32Field pageType = PBField.initInt32(0);
        public final PBInt32Field position = PBField.initInt32(0);
        public final PBRepeatMessageField<CookieEntry> cookies = PBField.initRepeatMessage(CookieEntry.class);
    }

    public static final class CookieEntry extends MessageMicro<CookieEntry> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 18},
                new String[]{"key", "value"},
                new Object[]{0, ""}, CookieEntry.class);
        public final PBInt32Field key = PBField.initInt32(0);
        public final PBStringField value = PBField.initString("");
    }
}
