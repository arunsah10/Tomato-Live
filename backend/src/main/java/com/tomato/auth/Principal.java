package com.tomato.auth;

import com.tomato.common.ApiException;

public record Principal(String id, Role role) {
    public void require(Role... roles) {
        for (Role r : roles) if (r == role) return;
        throw ApiException.forbidden();
    }
    /** For /riders/{id}/... : only that rider or an admin. */
    public void requireRider(String riderId) {
        if (role != Role.ADMIN && !(role == Role.RIDER && id.equals(riderId))) throw ApiException.forbidden();
    }
}
