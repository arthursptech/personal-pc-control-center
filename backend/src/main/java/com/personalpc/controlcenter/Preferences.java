package com.personalpc.controlcenter;

import java.util.Base64;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class Preferences {
    private final JdbcTemplate db;

    Preferences(JdbcTemplate db) { this.db = db; }

    record Limits(int cpu, int gpu, int hotspot) {}
    record GameEdit(String title, String coverImage) {}

    @GetMapping("/settings/thermal")
    Limits limits() {
        return db.queryForObject("SELECT cpu, gpu, hotspot FROM thermal_settings",
                (row, index) -> new Limits(row.getInt(1), row.getInt(2), row.getInt(3)));
    }

    @PutMapping("/settings/thermal")
    Limits changeLimits(@RequestBody Limits limits) {
        if (limits.cpu < 40 || limits.cpu > 110 || limits.gpu < 40 || limits.gpu > 110
                || limits.hotspot < 40 || limits.hotspot > 120) throw invalid();
        db.update("UPDATE thermal_settings SET cpu=?, gpu=?, hotspot=?", limits.cpu, limits.gpu, limits.hotspot);
        return limits;
    }

    @PutMapping("/games/{id}")
    void edit(@PathVariable long id, @RequestBody GameEdit game) {
        if (game.title == null || game.title.isBlank() || game.title.length() > 120
                || game.title.chars().anyMatch(Character::isISOControl)) throw invalid();
        if (game.coverImage != null) checkCover(game.coverImage);
        int changed = db.update("""
                UPDATE games SET title=?, auto_discovered=false,
                    auto_cover=auto_cover AND cover_image IS NOT DISTINCT FROM CAST(? AS text), cover_image=?
                WHERE id=?
                """, game.title.strip(), game.coverImage, game.coverImage, id);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    // The PC can fill missing Steam art, but never replace a user's choice.
    @PutMapping("/games/{id}/steam-cover")
    void importCover(@PathVariable long id, @RequestBody GameEdit game) {
        checkCover(game.coverImage);
        db.update("UPDATE games SET cover_image=? WHERE id=? AND auto_cover AND cover_image IS NULL", game.coverImage, id);
    }

    private static void checkCover(String image) {
        String prefix = "data:image/jpeg;base64,";
        if (image == null || !image.startsWith(prefix) || image.length() > 400000) throw invalid();
        try {
            byte[] bytes = Base64.getDecoder().decode(image.substring(prefix.length()));
            if (bytes.length < 4 || bytes[0] != -1 || bytes[1] != -40 || bytes[2] != -1) throw invalid();
        } catch (IllegalArgumentException e) { throw invalid(); }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid library or thermal settings");
    }
}
