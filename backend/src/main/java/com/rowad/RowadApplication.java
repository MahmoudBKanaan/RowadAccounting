package com.rowad;

import com.rowad.identity.BootstrapManagerCommand;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class RowadApplication {
    public static void main(String[] args) {
        if (args.length > 0 && "bootstrap-manager".equals(args[0])) {
            BootstrapManagerCommand.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        SpringApplication.run(RowadApplication.class, args);
    }
}
