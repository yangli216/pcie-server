package com.regionalai.floatingball.server.modules.adminui.controller;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class AdminUiController {

    @GetMapping("/")
    public String root() {
        return "redirect:/admin/";
    }

    @GetMapping("/admin")
    public String adminRoot() {
        return "redirect:/admin/";
    }

    @GetMapping({"/admin/", "/admin/index.html"})
    public ResponseEntity<ClassPathResource> adminIndex() {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.TEXT_HTML)
            .body(new ClassPathResource("static/admin/index.html"));
    }
}
