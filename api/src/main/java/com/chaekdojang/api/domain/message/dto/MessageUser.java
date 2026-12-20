package com.chaekdojang.api.domain.message.dto;

import com.chaekdojang.api.domain.user.User;

/** 쪽지 화면에 보이는 상대. 탈퇴한 사용자는 사진 없이 이름을 가린다(id 는 지난 대화를 열고 지우는 데만 쓴다). */
public record MessageUser(Long id, String nickname, String profileImage, boolean deleted) {
    public static MessageUser from(User user) {
        if (user.getDeletedAt() != null) {
            return new MessageUser(user.getId(), "탈퇴한 사용자", null, true);
        }
        return new MessageUser(user.getId(), user.getNickname(), user.getProfileImage(), false);
    }
}
