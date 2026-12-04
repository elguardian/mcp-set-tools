package io.github.elguardian.mcpsettools.status.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.WeekFields;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Path helpers and previous-TODO finder for the year/month folder structure. */
final class TodoFiles {

    private TodoFiles() {}

    static Path monthDir(Path base, LocalDate date) {
        return base.resolve(String.valueOf(date.getYear()))
                   .resolve(String.format("%02d", date.getMonthValue()));
    }

    static Path monthDir(Path base, YearMonth month) {
        return base.resolve(String.valueOf(month.getYear()))
                   .resolve(String.format("%02d", month.getMonthValue()));
    }

    static Path todoFile(Path base, LocalDate date) {
        return monthDir(base, date).resolve("TODO_" + date + ".md");
    }

    static Path weekFile(Path base, LocalDate date) {
        int week = date.get(WeekFields.ISO.weekOfWeekBasedYear());
        int year = date.get(WeekFields.ISO.weekBasedYear());
        return monthDir(base, date).resolve("WEEK_" + year + "-W" + String.format("%02d", week) + ".md");
    }

    static Path monthFile(Path base, YearMonth month) {
        return monthDir(base, month).resolve("MONTH_" + month + ".md");
    }

    /**
     * Most recent TODO_*.md strictly before today, scanning today's month dir first,
     * then the previous month's dir to handle month-boundary carry-forward.
     */
    static Optional<Path> previousTodo(Path base, LocalDate today) throws IOException {
        Optional<Path> found = latestTodoBefore(monthDir(base, today), today);
        if (found.isPresent()) {
            return found;
        }
        YearMonth prev = YearMonth.from(today).minusMonths(1);
        return latestTodoBefore(monthDir(base, prev.atEndOfMonth()), today);
    }

    private static Optional<Path> latestTodoBefore(Path dir, LocalDate today) throws IOException {
        if (!Files.isDirectory(dir)) {
            return Optional.empty();
        }
        try (var stream = Files.list(dir)) {
            List<Path> candidates = stream
                    .filter(p -> p.getFileName().toString().matches("TODO_\\d{4}-\\d{2}-\\d{2}\\.md"))
                    .filter(p -> {
                        try {
                            LocalDate d = LocalDate.parse(
                                    p.getFileName().toString().replace("TODO_", "").replace(".md", ""));
                            return d.isBefore(today);
                        } catch (Exception e) {
                            return false;
                        }
                    })
                    .sorted(Comparator.comparing(Path::getFileName).reversed())
                    .toList();
            return candidates.isEmpty() ? Optional.empty() : Optional.of(candidates.get(0));
        }
    }
}
