package me.teble.xposed.autodaily.hook.oidb.protocol;

import com.tencent.mobileqq.pb.MessageMicro;
import com.tencent.mobileqq.pb.PBBoolField;
import com.tencent.mobileqq.pb.PBEnumField;
import com.tencent.mobileqq.pb.PBField;
import com.tencent.mobileqq.pb.PBInt32Field;
import com.tencent.mobileqq.pb.PBInt64Field;
import com.tencent.mobileqq.pb.PBRepeatField;
import com.tencent.mobileqq.pb.PBRepeatMessageField;
import com.tencent.mobileqq.pb.PBStringField;
import com.tencent.mobileqq.pb.PBUInt32Field;

public final class QZonePublishProtocol {
    private QZonePublishProtocol() {
    }

    public static final class PublishFeedReq extends MessageMicro<PublishFeedReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18}, new String[]{"ext_info", "feed"},
                new Object[]{null, null}, PublishFeedReq.class);
        public CommonExt ext_info = new CommonExt();
        public Feed feed = new Feed();
    }

    public static final class Entry extends MessageMicro<Entry> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18}, new String[]{"key", "value"}, new Object[]{"", ""}, Entry.class);
        public final PBStringField key = PBField.initString("");
        public final PBStringField value = PBField.initString("");
    }

    public static final class CommonExt extends MessageMicro<CommonExt> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10}, new String[]{"map_info"}, new Object[]{null}, CommonExt.class);
        public final PBRepeatMessageField<Entry> map_info = PBField.initRepeatMessage(Entry.class);
    }

    public static final class Feed extends MessageMicro<Feed> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 34, 170},
                new String[]{"cell_common", "cell_user_info", "cell_summary", "cell_right"},
                new Object[]{null, null, null, null}, Feed.class);
        public FeedCellCommon cell_common = new FeedCellCommon();
        public FeedCellUserInfo cell_user_info = new FeedCellUserInfo();
        public FeedCellSummary cell_summary = new FeedCellSummary();
        public FeedCellRight cell_right = new FeedCellRight();
    }

    public static final class FeedCellCommon extends MessageMicro<FeedCellCommon> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 16, 24, 58, 96, 104, 122, 128, 136, 144, 152, 160},
                new String[]{"app_id", "sub_id", "time", "client_key", "feed_type", "feed_sub_type",
                        "union_id", "feed_biz_type", "feature_flag", "operate_mask", "update_time", "disappear_time"},
                new Object[]{0, 0, 0L, "", 0, 0, null, 0, 0, 0, 0L, 0L}, FeedCellCommon.class);
        public final PBInt32Field app_id = PBField.initInt32(0);
        public final PBInt32Field sub_id = PBField.initInt32(0);
        public final PBInt64Field time = PBField.initInt64(0L);
        public final PBStringField client_key = PBField.initString("");
        public final PBEnumField feed_type = PBField.initEnum(0);
        public final PBEnumField feed_sub_type = PBField.initEnum(0);
        public UnionID union_id = new UnionID();
        public final PBUInt32Field feed_biz_type = PBField.initUInt32(0);
        public final PBInt32Field feature_flag = PBField.initInt32(0);
        public final PBInt32Field operate_mask = PBField.initInt32(0);
        public final PBInt64Field update_time = PBField.initInt64(0L);
        public final PBInt64Field disappear_time = PBField.initInt64(0L);
    }

    public static final class UnionID extends MessageMicro<UnionID> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 26}, new String[]{"uf_key", "ugc_id", "feed_id"},
                new Object[]{"", "", ""}, UnionID.class);
        public final PBStringField uf_key = PBField.initString("");
        public final PBStringField ugc_id = PBField.initString("");
        public final PBStringField feed_id = PBField.initString("");
    }

    public static final class FeedCellUserInfo extends MessageMicro<FeedCellUserInfo> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10}, new String[]{"user"}, new Object[]{null}, FeedCellUserInfo.class);
        public User user = new User();
    }

    public static final class User extends MessageMicro<User> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{106}, new String[]{"uin"}, new Object[]{""}, User.class);
        public final PBStringField uin = PBField.initString("");
    }

    public static final class FeedCellSummary extends MessageMicro<FeedCellSummary> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 16}, new String[]{"summary", "has_more"},
                new Object[]{null, false}, FeedCellSummary.class);
        public final PBRepeatMessageField<RichMsg> summary = PBField.initRepeatMessage(RichMsg.class);
        public final PBBoolField has_more = PBField.initBool(false);
    }

    public static final class FeedCellRight extends MessageMicro<FeedCellRight> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 34}, new String[]{"desc", "icon", "right"},
                new Object[]{"", "", null}, FeedCellRight.class);
        public final PBStringField desc = PBField.initString("");
        public final PBStringField icon = PBField.initString("");
        public UgcRight right = new UgcRight();
    }

    public static final class UgcRight extends MessageMicro<UgcRight> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8}, new String[]{"type"}, new Object[]{0}, UgcRight.class);
        public final PBRepeatField<Integer> type = PBField.initRepeat(PBEnumField.__repeatHelper__);
    }

    public static final class RichMsg extends MessageMicro<RichMsg> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 18}, new String[]{"type", "content"}, new Object[]{0, ""}, RichMsg.class);
        public final PBEnumField type = PBField.initEnum(0);
        public final PBStringField content = PBField.initString("");
    }
}
