package org.edu_sharing.spring.security.basic;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;

public class HeadersConfig {
    public static void config(HttpSecurity http) throws Exception {
        //disable frame options here so that header config is used
        http.headers(h -> h.frameOptions(fo -> fo.disable()));
        http.headers(c -> c.addHeaderWriter(new ConfiguredHeadersWriter()));
    }

}
