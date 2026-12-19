package com.example.campusrepair.repository;

import com.example.campusrepair.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 用户数据访问；四种登录方式分别按用户名、手机号、邮箱、微信 openid 检索。 */
public interface UserRepository extends JpaRepository<User, Long> {

    /** 按角色查询未删除用户（手工派单的师傅下拉）。 */
    List<User> findByRoleAndIsDeleted(String role, Integer isDeleted);

    Optional<User> findByUsernameAndIsDeleted(String username, Integer isDeleted);

    Optional<User> findByStudentNoAndIsDeleted(String studentNo, Integer isDeleted);

    Optional<User> findByPhoneAndIsDeleted(String phone, Integer isDeleted);

    Optional<User> findByPhoneHashAndIsDeleted(String phoneHash, Integer isDeleted);

    Optional<User> findByEmailAndIsDeleted(String email, Integer isDeleted);

    Optional<User> findByEmailHashAndIsDeleted(String emailHash, Integer isDeleted);

    Optional<User> findByWxOpenidAndIsDeleted(String wxOpenid, Integer isDeleted);

    Optional<User> findByWxHashAndIsDeleted(String wxHash, Integer isDeleted);

    Optional<User> findByIdAndIsDeleted(Long id, Integer isDeleted);

    boolean existsByUsername(String username);

    boolean existsByStudentNo(String studentNo);
}