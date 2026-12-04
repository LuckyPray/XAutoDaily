package me.teble.xposed.autodaily.hook.oidb.protocol;

import com.tencent.mobileqq.pb.MessageMicro;
import com.tencent.mobileqq.pb.PBBoolField;
import com.tencent.mobileqq.pb.PBField;
import com.tencent.mobileqq.pb.PBInt32Field;
import com.tencent.mobileqq.pb.PBInt64Field;
import com.tencent.mobileqq.pb.PBRepeatMessageField;
import com.tencent.mobileqq.pb.PBStringField;

public final class IntimateSpaceProtocol {
    private IntimateSpaceProtocol() {
    }

    public static final class User extends MessageMicro<User> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18},
                new String[]{"uid", "nick"},
                new Object[]{"", ""}, User.class);
        public final PBStringField uid = PBField.initString("");
        public final PBStringField nick = PBField.initString("");
    }

    public static final class SpaceListReq extends MessageMicro<SpaceListReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 24, 32},
                new String[]{"user", "need_space_id_only", "skip_relation_verification"},
                new Object[]{null, false, false}, SpaceListReq.class);
        public User user = new User();
        public final PBBoolField need_space_id_only = PBField.initBool(false);
        public final PBBoolField skip_relation_verification = PBField.initBool(false);
    }

    public static final class SpaceListRsp extends MessageMicro<SpaceListRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10}, new String[]{"spaces"}, new Object[]{null}, SpaceListRsp.class);
        public final PBRepeatMessageField<Space> spaces = PBField.initRepeatMessage(Space.class);
    }

    public static final class Space extends MessageMicro<Space> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 16, 26, 34},
                new String[]{"space_type", "space_status", "space_id", "user"},
                new Object[]{0, 0, "", null}, Space.class);
        public final PBInt32Field space_type = PBField.initInt32(0);
        public final PBInt32Field space_status = PBField.initInt32(0);
        public final PBStringField space_id = PBField.initString("");
        public final PBRepeatMessageField<User> user = PBField.initRepeatMessage(User.class);
    }

    public static final class SigninReq extends MessageMicro<SigninReq> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18, 26, 34},
                new String[]{"bus_id", "target", "sub_bus_id", "source"},
                new Object[]{"", "", "", ""}, SigninReq.class);
        public final PBStringField bus_id = PBField.initString("");
        public final PBStringField target = PBField.initString("");
        public final PBStringField sub_bus_id = PBField.initString("");
        public final PBStringField source = PBField.initString("");
    }

    public static final class SigninRsp extends MessageMicro<SigninRsp> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10},
                new String[]{"bus_detail"},
                new Object[]{null}, SigninRsp.class);
        public BusSigninDetail bus_detail = new BusSigninDetail();
    }

    public static final class BusSigninDetail extends MessageMicro<BusSigninDetail> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{10, 18},
                new String[]{"any_count", "all_count"},
                new Object[]{null, null}, BusSigninDetail.class);
        public SigninCount any_count = new SigninCount();
        public SigninCount all_count = new SigninCount();
    }

    public static final class SigninCount extends MessageMicro<SigninCount> {
        static final FieldMap __fieldMap__ = MessageMicro.initFieldMap(
                new int[]{8, 16},
                new String[]{"accumulative_signin_days", "continuous_signin_days"},
                new Object[]{0L, 0L}, SigninCount.class);
        public final PBInt64Field accumulative_signin_days = PBField.initInt64(0L);
        public final PBInt64Field continuous_signin_days = PBField.initInt64(0L);
    }

}
