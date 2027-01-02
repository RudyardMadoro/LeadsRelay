package com.leadsrelay.iam;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class MarketingTraffic extends OncePerRequestFilter {
    private final PlatformEvents events;
    private static final Set<String> READ=Set.of("/api/public/pricing","/api/public/website");
    private static final Set<String> WRITE=Set.of("/api/public/contact-enquiries","/api/public/demo-requests","/api/public/visits");
    MarketingTraffic(PlatformEvents events){this.events=events;}

    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
        throws IOException,ServletException {
        String path=request.getServletPath();
        if(path.isEmpty())path=request.getRequestURI().substring(request.getContextPath().length());
        boolean registration=path.equals("/api/registration") && "POST".equals(request.getMethod());
        if(!path.startsWith("/api/public/") && !registration || request.getMethod().equals("OPTIONS")){
            chain.doFilter(request,response);return;
        }
        boolean read=READ.contains(path) && request.getMethod().equals("GET");
        if(!read && !registration && !(WRITE.contains(path)&&request.getMethod().equals("POST"))){
            response.setStatus(404);return;
        }
        try {
            if(!registration) events.limit("website:"+(read?"read":path.endsWith("/visits")?"visit":"form")+":"+request.getRemoteAddr(),
                read?600:path.endsWith("/visits")?300:12);
        } catch(ApiException e) {
            if(e.status()!=HttpStatus.TOO_MANY_REQUESTS) throw e;
            response.setStatus(429);response.setHeader("Retry-After","900");return;
        }
        if(read) {chain.doFilter(request,response);return;}
        int limit=registration?32768:16384;
        if(request.getContentLengthLong()>limit){response.setStatus(413);return;}
        byte[] bytes=request.getInputStream().readNBytes(limit+1);
        if(bytes.length>limit){response.setStatus(413);return;}
        chain.doFilter(new HttpServletRequestWrapper(request){
            final ByteArrayInputStream body=new ByteArrayInputStream(bytes);
            @Override public ServletInputStream getInputStream(){
                return new ServletInputStream(){
                    @Override public int read(){return body.read();}
                    @Override public int read(byte[] b,int off,int len){return body.read(b,off,len);}
                    @Override public boolean isFinished(){return body.available()==0;}
                    @Override public boolean isReady(){return true;}
                    @Override public void setReadListener(ReadListener r){throw new UnsupportedOperationException();}
                };
            }
        },response);
    }
}
