package com.pandora.coreservice.controller;

import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.repo.UserRepository;

import java.util.Optional;

import static org.mockito.Mockito.when;

final class AccountSessionFixture {
    private AccountSessionFixture() {}

    static void accept(UserRepository users, User user) {
        when(users.findSessionById(user.getId())).thenReturn(Optional.of(new UserRepository.SessionState() {
            @Override public Role getRole() { return user.getRole(); }
            @Override public boolean getEnabled() { return user.isEnabled(); }
            @Override public long getSessionVersion() { return user.getSessionVersion(); }
        }));
    }
}
