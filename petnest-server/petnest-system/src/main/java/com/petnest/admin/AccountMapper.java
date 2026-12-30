package com.petnest.admin;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AccountMapper {
    record Account(long id, String username, String passwordHash, String displayName, String accountType, boolean enabled) {}

    Account findByUsername(@Param("username") String username);
    List<String> findPermissions(@Param("accountId") long accountId);
}

