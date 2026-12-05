package kr.chosun.shuttle.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import kr.chosun.shuttle.domain.Bus;
import kr.chosun.shuttle.web.ApiException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** /v1/admin/**, /v1/driver/** 요청의 Bearer 토큰을 확인한다. (로그인 엔드포인트는 WebConfig에서 제외) */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    /** 인증된 기사의 차량 ID가 담기는 요청 속성. */
    public static final String BUS_ID = "auth.busId";
    public static final String BUS_NAME = "auth.busName";

    private static final String BEARER = "Bearer ";

    private final AuthService auth;

    public AuthInterceptor(AuthService auth) {
        this.auth = auth;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        String token = header != null && header.startsWith(BEARER) ? header.substring(BEARER.length()).trim() : null;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.startsWith("/v1/admin/")) {
            if (!auth.isValidAdmin(token)) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "관리자 로그인이 필요합니다");
            }
            return true;
        }
        Bus bus = auth.resolveDriver(token)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "기사 로그인이 필요합니다"));
        request.setAttribute(BUS_ID, bus.getId());
        request.setAttribute(BUS_NAME, bus.getName());
        return true;
    }
}
