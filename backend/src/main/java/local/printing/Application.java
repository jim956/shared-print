package local.printing;

import java.time.Duration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(Application.Settings.class)
public class Application {
    @ConfigurationProperties("printing")
    public record Settings(String host, int port, String printer, boolean tls, String user,
                           String password, Duration timeout, String usbSysRoot, String usbSerial) {}

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
