package kr.chosun.shuttle.web;

import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
public class PageController {

    @GetMapping("/")
    String student() {
        return "student";
    }

    @GetMapping("/driver")
    String driver() {
        return "driver";
    }

    @GetMapping("/admin")
    String admin() {
        return "admin";
    }

    @GetMapping("/healthz")
    @ResponseBody
    ResponseEntity<String> health() {
        return ResponseEntity.ok("ok");
    }
}
