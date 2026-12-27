package com.jankinwu.flynarwhal.core.util;

import com.jankinwu.flynarwhal.core.danmu.util.PublicUrlGuard;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

public final class RestTemplateFactory {
    private RestTemplateFactory() {
    }

    public static RestTemplate create(Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) connectTimeout.toMillis());
        factory.setReadTimeout((int) readTimeout.toMillis());
        RestTemplate template = new RestTemplate(factory);
        List<ClientHttpRequestInterceptor> interceptors = new ArrayList<>(template.getInterceptors());
        interceptors.add(new PublicUrlInterceptor());
        template.setInterceptors(interceptors);
        return template;
    }

    /**
     * Every RestTemplate call created by this factory is restricted to public
     * HTTP(S) targets, including redirects handled by the underlying factory.
     */
    private static final class PublicUrlInterceptor implements ClientHttpRequestInterceptor {
        @Override
        public ClientHttpResponse intercept(HttpRequest request, byte[] body,
                                            ClientHttpRequestExecution execution) throws IOException {
            URI uri = request.getURI();
            if (!PublicUrlGuard.isAllowedHttpUrl(uri.toString())) {
                throw new IOException("Blocked non-public HTTP target");
            }
            return execution.execute(request, body);
        }
    }
}
