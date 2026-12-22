package cn.byfragments.resume.account;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import org.apache.ibatis.annotations.*;

@Mapper
interface UserMapper extends BaseMapper<User> {
    @Insert("""
        INSERT INTO users(id,email,role,enabled,created_at)
        VALUES(gen_random_uuid(),#{email},'user',true,now()) ON CONFLICT(email) DO NOTHING
        """)
    void register(String email);

    @Update("UPDATE users SET enabled=#{enabled} WHERE id=#{id}::uuid")
    int setEnabled(String id, boolean enabled);
}
