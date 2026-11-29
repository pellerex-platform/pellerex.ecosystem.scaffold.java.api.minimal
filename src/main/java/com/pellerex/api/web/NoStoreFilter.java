package com.pellerex.api.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Every reply says {@code Cache-Control: no-store}: health answers, the app's own routes,
 * refusals and error answers alike, so no browser or cache along the way keeps a copy of a reply
 * that may hold a caller's data. The header is set before the request is served, so it stays on
 * the reply whatever answers it, Spring's error page included. No other cache header is added.
 *
 * <p>It runs right after {@link CorrelationIdFilter}, ahead of every filter of the app and of
 * Spring that can answer a request.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class NoStoreFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        filterChain.doFilter(request, response);
    }
}
