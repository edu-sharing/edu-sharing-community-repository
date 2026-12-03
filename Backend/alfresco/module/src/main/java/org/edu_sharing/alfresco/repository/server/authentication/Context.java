package org.edu_sharing.alfresco.repository.server.authentication;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.httpclient.HttpMethodBase;
import org.apache.http.client.methods.RequestBuilder;
import org.apache.log4j.Logger;
import org.apache.logging.log4j.ThreadContext;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
public class Context {

    /**
     * max number of nodes that are stored in the session for a temporary access via usage
     */
    private static final int MAX_SINGLE_USE_NODEIDS = 50;
    private static final ThreadLocal<Context> instance = new ThreadLocal<>();
    private static ServletContext globalContext;

    private final HttpServletRequest request;
    private final HttpServletResponse response;

    /**
     * The single header B3 form. Spring Boot sends this one for
     * {@code management.tracing.propagation.type=b3} (rendering2 does), while {@code b3_multi}
     * and Istio/Envoy send the {@code X-B3-*} headers - both have to be understood here.
     */
    public static final String B3_SINGLE_HEADER = "b3";

    private B3 b3 = new B3() { };


    private Context(HttpServletRequest request, HttpServletResponse response) {
        this.request = request;
        this.response = response;
    }

    @Nullable
    public static Context getCurrentInstance() {
        return instance.get();
    }

    @Nullable
    public static Context getCurrentContextForCustomThreads(){
        Context context = getCurrentInstance();
        if(context != null){
            String serverName = (context.getRequest() != null) ? context.getRequest().getServerName() : null;
            String locale = (context.getRequest() != null && context.getRequest().getSession(false) != null)
                    ? (String)context.getRequest().getSession(false).getAttribute(CCConstants.AUTH_LOCALE)
                    : null;

            HttpSessionAdapter session = new HttpSessionAdapter(){
                @Override
                public Object getAttribute(String name) {
                    if(CCConstants.AUTH_LOCALE.equals(name)){
                        return locale;
                    }
                    return null;
                }
            };
            HttpServletRequestAdapter adapter = new HttpServletRequestAdapter(){
                @Override
                public HttpSession getSession(boolean create) {
                    return session;
                }

                @Override
                public String getServerName() {
                    return serverName;
                }
            };

            Context newContext = new Context(adapter,null);
            newContext.init();
            return newContext;
        }
        return null;
    }

    @Nullable
    public static ServletContext getGlobalContext() {
        return globalContext;
    }

    @Nullable
    public static Context setInstance(Context context){
        instance.set(context);
        return context;
    }

    @NotNull
    public static Context newInstance(HttpServletRequest request, HttpServletResponse response, ServletContext servletContext) {
        Context context = new Context(request,response);
        if(globalContext==null)
            globalContext=servletContext;
        context.init();
        instance.set(context);
        return context;
    }

    private void init() {
        // callers may send either B3 form; the multi header one wins when both are present
        SingleB3 single = SingleB3.parse(request.getHeader(B3_SINGLE_HEADER));
        b3 = new B3() {

            @Override
            public String getTraceId() {
                String multi = request.getHeader("X-B3-TraceId");
                return multi != null ? multi : single.traceId();
            }

            @Override
            public String getClientTraceId() {
                return request.getHeader("X-Client-Trace-Id");
            }

            @Override
            public String getSpanId() {
                String multi = request.getHeader("X-B3-SpanId");
                return multi != null ? multi : single.spanId();
            }

            @Override
            public boolean isSampled() {
                String multi = request.getHeader("X-B3-Sampled");
                // "d" is debug, which implies sampled
                String sampled = multi != null ? multi : single.sampled();
                return "1".equals(sampled) || "d".equals(sampled);
            }

            @Override
            public String toString() {
                if (getTraceId() != null) {
                    return "TraceId: " + getTraceId();
                }
                return "";
            }

            private boolean isX3Header(String header) {
                return header.toUpperCase().startsWith("X-B3-") ||
                        header.toUpperCase().startsWith("X-OT-") ||
                        header.equalsIgnoreCase("X-Request-Id") ||
                        header.equalsIgnoreCase(B3_SINGLE_HEADER) ||
                        header.equalsIgnoreCase("X-Client-Trace-Id");
            }

            @Override
            public Map<String, String> getX3Headers() {
                try {
                    return Collections.list(request.getHeaderNames()).stream()
                            .filter(this::isX3Header)
                            .collect(Collectors.toMap(
                                    k -> k,
                                    request::getHeader
                            ));
                } catch (Throwable t) {
                    Logger.getLogger(Context.class).warn("Unexpected error while fetching x3 headers", t);
                    return Collections.emptyMap();
                }
            }
        };

        if(b3.getTraceId() != null) {
            ThreadContext.put("TraceId", b3.getTraceId());
        }
        if(b3.getClientTraceId() != null) {
            ThreadContext.put("ClientTraceId", b3.getClientTraceId());
        }
        if(b3.getSpanId() != null) {
            ThreadContext.put("SpanId", b3.getSpanId());
        }
    }

    /**
     * The `b3` single header: {@code {traceId}-{spanId}[-{samplingState}[-{parentSpanId}]]},
     * or just {@code 0} to deny sampling (no ids). Ids are 16 or 32 hex characters (trace) and
     * 16 (span); the sampling state is {@code 0}, {@code 1} or {@code d} (debug).
     * <p>
     * Anything that does not match is ignored rather than rejected - a malformed trace header
     * must not fail the request, it only costs the correlation.
     *
     * @see <a href="https://github.com/openzipkin/b3-propagation#single-header">b3 single header</a>
     */
    static final class SingleB3 {

        private static final SingleB3 NONE = new SingleB3(null, null, null);
        private static final Pattern PATTERN = Pattern.compile(
                "^([0-9a-fA-F]{16}|[0-9a-fA-F]{32})-([0-9a-fA-F]{16})(?:-([01d])(?:-[0-9a-fA-F]{16})?)?$");

        private final String traceId;
        private final String spanId;
        private final String sampled;

        private SingleB3(@Nullable String traceId, @Nullable String spanId, @Nullable String sampled) {
            this.traceId = traceId;
            this.spanId = spanId;
            this.sampled = sampled;
        }

        @Nullable
        String traceId() {
            return traceId;
        }

        @Nullable
        String spanId() {
            return spanId;
        }

        @Nullable
        String sampled() {
            return sampled;
        }

        @NotNull
        static SingleB3 parse(@Nullable String header) {
            if (header == null || header.isBlank()) {
                return NONE;
            }
            String value = header.trim();
            // "b3: 0" is the sampling decision alone, without any ids
            if ("0".equals(value) || "1".equals(value) || "d".equals(value)) {
                return new SingleB3(null, null, value);
            }
            Matcher matcher = PATTERN.matcher(value);
            return matcher.matches()
                    ? new SingleB3(matcher.group(1), matcher.group(2), matcher.group(3))
                    : NONE;
        }
    }

    public static void release() {
        instance.remove();
    }

    @Nullable
    public HttpServletRequest getRequest() {
        return request;
    }

    @Nullable
    public B3 getB3() {
        return b3;
    }

    @Nullable
    public HttpServletResponse getResponse() {
        return response;
    }

    @Nullable
    public String getSessionAttribute(String key){
        String sessionAtt = null;
        if(this.getRequest() != null
                && this.getRequest().getSession() != null){
            sessionAtt = (String)this.getRequest().getSession().getAttribute(key);
        }
        return sessionAtt;
    }

    /**
     * is the given nodeId in the current context of an lms access?
     * @param nodeId
     * @return
     */
    public boolean isSingleUseNodeId(String nodeId) {
        List<String> list = null;
        if(this.getRequest() != null && this.getRequest().getSession() != null){
            list = (List<String>) this.getRequest().getSession().getAttribute(CCConstants.AUTH_SINGLE_USE_NODEIDS);
        }
        if(list == null) {
            return false;
        }
        return list.contains(nodeId);
    }

    /**
     * add the given node to the context of an lms access
     * @param nodeId
     */
    public synchronized void addSingleUseNode(String nodeId) {
        List<String> list = null;
        if (this.getRequest() == null) {
            log.error("addSingleUseNode was called without context; can not store id in session");
            return;
        }
        HttpSession session = this.getRequest().getSession();
        synchronized (session) {
            list = (List<String>) session.getAttribute(CCConstants.AUTH_SINGLE_USE_NODEIDS);
            if (list == null) {
                list = new ArrayList<>();
            }
            if (list.contains(nodeId)) {
                return;
            }
            list.add(nodeId);
            while (list.size() > MAX_SINGLE_USE_NODEIDS) {
                list.remove(0);
            }
            session.setAttribute(CCConstants.AUTH_SINGLE_USE_NODEIDS, list);
        }
    }

    /**
     * set the user of the lms access (must be part of the signed data, otherwise it could be faked).
     * null removes the user, so that a previous user does not apply to a later access without (signed) user
     */
    public void setSingleUseNodeUser(@Nullable String userId) {
        if (this.getRequest() == null) {
            log.error("setSingleUseNodeUser was called without context; can not store user in session");
            return;
        }
        HttpSession session = this.getRequest().getSession();
        if (userId == null) {
            session.removeAttribute(CCConstants.AUTH_SINGLE_USE_NODE_USER);
        } else {
            session.setAttribute(CCConstants.AUTH_SINGLE_USE_NODE_USER, userId);
        }
    }

    /**
     * @return the (signed) user of the lms access, null if not known
     */
    @Nullable
    public String getSingleUseNodeUser() {
        return getSessionAttribute(CCConstants.AUTH_SINGLE_USE_NODE_USER);
    }

    @Nullable
    public String getSessionId(){
        if(this.getRequest() != null
                && this.getRequest().getSession() != null){
            return this.request.getSession().getId();
        }
        return null;
    }

    @Nullable
    public String getLocale(){
        return getSessionAttribute(CCConstants.AUTH_LOCALE);
    }

    @Nullable
    public String getAuthType(){
        return getSessionAttribute(CCConstants.AUTH_TYPE);
    }

    @Nullable
    public String getAccessToken(){
        return getSessionAttribute(CCConstants.AUTH_ACCESS_TOKEN);
    }

    @Nullable
    public String getAuthErrorStatus(){
        Object attribute = request.getAttribute(CCConstants.AUTH_ERROR_STATUS);
        if(attribute == null) {
            return null;
        }
        return attribute.toString();
    }

    public interface B3 {

        @Nullable
        default String getTraceId() {
            return null;
        }

        @Nullable
        default String getClientTraceId() {
            return null;
        }

        @Nullable
        default String getSpanId() {
            return null;
        }

        default boolean isSampled() {
            return false;
        }

        default void addToRequest(RequestBuilder request) {
            for (Map.Entry<String, String> header : getX3Headers().entrySet()) {
                request.setHeader(header.getKey(), header.getValue());
            }
        }
        default void addToRequest(HttpMethodBase get) {
            for (Map.Entry<String, String> header : getX3Headers().entrySet()) {
                get.addRequestHeader(header.getKey(), header.getValue());
            }
        }

        default Map<String, String> getX3Headers() {
            return Collections.emptyMap();
        };
    }
}

