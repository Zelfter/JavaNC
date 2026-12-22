package com.gofoody.identity;

import com.gofoody.common.Headers;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.ext.Provider;

import java.util.UUID;

@Provider
public class CorrelationIdFilter implements ContainerRequestFilter, ContainerResponseFilter {
    @Override
    public void filter(ContainerRequestContext req) {
        String cid = req.getHeaderString(Headers.CORRELATION_ID);
        if (cid == null || cid.isBlank()) {
            cid = UUID.randomUUID().toString();
            req.getHeaders().putSingle(Headers.CORRELATION_ID, cid);
        }
        req.setProperty(Headers.CORRELATION_ID, cid);
    }

    @Override
    public void filter(ContainerRequestContext req, ContainerResponseContext res) {
        Object cid = req.getProperty(Headers.CORRELATION_ID);
        if (cid != null) {
            res.getHeaders().putSingle(Headers.CORRELATION_ID, cid.toString());
        }
    }
}

