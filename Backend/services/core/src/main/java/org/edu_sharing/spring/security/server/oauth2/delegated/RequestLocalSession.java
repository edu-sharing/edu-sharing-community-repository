package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpSession;

import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link HttpSession} that lives in the memory of one request: no cookie is sent for it, nothing is written to the session store of Tomcat
 * (Redis), and it is gone when the request ends. See {@link RequestLocalSessionRequest}.
 */
public final class RequestLocalSession implements HttpSession {

    private final String id = UUID.randomUUID().toString();
    private final long creationTime = System.currentTimeMillis();
    private final ServletContext servletContext;
    private final Map<String, Object> attributes = new ConcurrentHashMap<>();
    private volatile boolean valid = true;
    private volatile int maxInactiveInterval = -1;

    public RequestLocalSession(ServletContext servletContext) {
        this.servletContext = servletContext;
    }

    boolean isValid() {
        return valid;
    }

    @Override
    public long getCreationTime() {
        return creationTime;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public long getLastAccessedTime() {
        return creationTime;
    }

    @Override
    public ServletContext getServletContext() {
        return servletContext;
    }

    @Override
    public void setMaxInactiveInterval(int interval) {
        this.maxInactiveInterval = interval;
    }

    @Override
    public int getMaxInactiveInterval() {
        return maxInactiveInterval;
    }

    @Override
    public Object getAttribute(String name) {
        checkValid();
        return attributes.get(name);
    }

    @Override
    public Enumeration<String> getAttributeNames() {
        checkValid();
        return Collections.enumeration(attributes.keySet());
    }

    @Override
    public void setAttribute(String name, Object value) {
        checkValid();
        if (value == null) {
            attributes.remove(name);
        } else {
            attributes.put(name, value);
        }
    }

    @Override
    public void removeAttribute(String name) {
        checkValid();
        attributes.remove(name);
    }

    @Override
    public void invalidate() {
        valid = false;
        attributes.clear();
    }

    @Override
    public boolean isNew() {
        return true;
    }

    private void checkValid() {
        if (!valid) {
            throw new IllegalStateException("the session of this request was invalidated");
        }
    }
}
