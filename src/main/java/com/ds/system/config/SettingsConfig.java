package com.ds.system.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 集中配置的 Bean 注册(独立配置类)。
 *
 * <p>为什么单独放一个配置类:AppSettings 是启动时从 .env 加载的单例(对齐 Python 版
 * app.config.settings 的全局单例语义),各层(JwtService / LsQuickstartClient /
 * AuthController)通过构造注入获取。若把它的 @Bean 方法放在 AppConfig 上,会形成
 * 「AppConfig 注入 jwtService → jwtService 需要 appSettings → appSettings 的工厂方法
 * 在 AppConfig 上 → 又要创建 AppConfig」的循环依赖(Boot 2.6+ 默认禁止)。
 * 独立配置类无任何依赖,彻底断开该环。
 */
@Configuration
public class SettingsConfig {

    @Bean
    public AppSettings appSettings() {
        return AppSettings.get();
    }
}
