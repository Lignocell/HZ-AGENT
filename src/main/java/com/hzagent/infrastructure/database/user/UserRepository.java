package com.hzagent.infrastructure.database.user;

import com.hzagent.domain.user.User;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends CrudRepository<User, Long> {
    @Modifying
    @Query("update `user` set memory_auto_extraction =:enabled where id=:userId")
    int updateMemoryAutoExtraction(@Param("userId") Long userId, @Param("enabled") boolean enabled);
}
