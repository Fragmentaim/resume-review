package cn.byfragments.resume.account;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
interface EmailLoginCodeMapper {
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
}
