package cn.byfragments.resume.account;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import org.apache.ibatis.annotations.*;

@Mapper
interface UserMapper extends BaseMapper<User> {
    @Insert("""
        INSERT INTO email_login_codes(email,digest,sent_at,expires_at,attempts)
        VALUES(#{email},#{digest},now(),now()+interval '5 minutes',0)
        ON CONFLICT(email) DO UPDATE SET digest=excluded.digest,sent_at=excluded.sent_at,
          expires_at=excluded.expires_at,attempts=0
        WHERE email_login_codes.sent_at <= now()-interval '1 minute'
        """)
    int reserveCode(String email, String digest);

    @Select(value = """
        UPDATE email_login_codes SET attempts=CASE WHEN digest=#{digest} THEN 5 ELSE attempts+1 END
        WHERE email=#{email} AND attempts<5 AND expires_at>now() RETURNING digest=#{digest}
        """, affectData = true)
    Boolean consumeCode(String email, String digest);

    @Insert("""
        INSERT INTO users(id,email,role,enabled,created_at)
        VALUES(gen_random_uuid(),#{email},'user',true,now()) ON CONFLICT(email) DO NOTHING
        """)
    void register(String email);

    @Update("UPDATE users SET enabled=#{enabled} WHERE id=#{id}::uuid")
    int setEnabled(String id, boolean enabled);
}
