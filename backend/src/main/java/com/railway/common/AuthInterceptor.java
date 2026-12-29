package com.railway.common;

import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AuthInterceptor implements HandlerInterceptor {

    @Autowired
    private JwtUtil jwtUtil;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        // OPTIONS requests pass through
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String token = request.getHeader("Authorization");
        if (token != null && token.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = token.substring(7).trim();
        }
        Claims claims = jwtUtil.parseToken(token);
        if (claims == null || claims.getExpiration() == null || claims.getSubject() == null
                || claims.get("userId", Long.class) == null) {
            throw new BizException("请先登录");
        }
        request.setAttribute("username", claims.getSubject());
        request.setAttribute("userId", claims.get("userId", Long.class));
        return true;
    }
}
