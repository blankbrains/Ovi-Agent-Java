package com.oviagent.host.server;

import com.oviagent.host.OviAgentProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Files;
import java.nio.file.Path;

/** 当配置了 web_dir（Docker 内置前端）时，把静态资源挂到 {@code /}（对应 Python 的 StaticFiles）。 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final OviAgentProperties properties;

    public WebConfig(OviAgentProperties properties) {
        this.properties = properties;
    }

    private boolean webEnabled() {
        Path webDir = properties.getWebDir();
        return webDir != null && Files.isDirectory(webDir);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path webDir = properties.getWebDir();
        if (webEnabled()) {
            // 用 file: 前缀并规范化为正斜杠，确保 Spring 能定位到外部目录的 index.html。
            String location = "file:" + webDir.toAbsolutePath().normalize().toString().replace('\\', '/') + "/";
            registry.addResourceHandler("/**")
                    .addResourceLocations(location)
                    .setCachePeriod(0);
        }
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        if (webEnabled()) {
            // 与 FastAPI StaticFiles(html=True) 对齐：/ 返回内置前端 index.html。
            registry.addRedirectViewController("/", "/index.html");
        }
    }
}
