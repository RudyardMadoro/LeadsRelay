package com.leadsrelay.iam;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class BrowserProtection extends OncePerRequestFilter {
    @Value("${app.allowed-origin}") private String origin;
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
        throws IOException,ServletException {
        String supplied=request.getHeader("Origin");
        String site=request.getHeader("Sec-Fetch-Site");
        if(!Set.of("GET","HEAD","OPTIONS").contains(request.getMethod())
            && (supplied!=null && !origin.equals(supplied) || supplied==null && site!=null && !"same-origin".equals(site))) {
            response.sendError(403); return;
        }
        chain.doFilter(request,response);
    }
}
