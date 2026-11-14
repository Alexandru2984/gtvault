package gtshop.controller;

import gtshop.security.CurrentUser;
import gtshop.security.RateLimit;
import gtshop.service.ProductQuestionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@Tag(name = "Q&A", description = "Întrebări și răspunsuri pe paginile de produs")
public class ProductQuestionController {
    private final ProductQuestionService qa;
    private final CurrentUser currentUser;

    public ProductQuestionController(ProductQuestionService qa, CurrentUser currentUser) {
        this.qa = qa;
        this.currentUser = currentUser;
    }

    public record TextRequest(String body) {}

    public record ReportRequest(String reason) {}

    @GetMapping("/rewards/{id}/questions")
    @Operation(summary = "Întrebările unui produs, cu cele mai utile răspunsuri")
    public Map<String, Object> list(@PathVariable String id, @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "5") int size) {
        return qa.list(id, page, size, currentUser.optionalId());
    }

    @PostMapping("/rewards/{id}/questions")
    @ResponseStatus(HttpStatus.CREATED)
    @RateLimit(name = "qa-write", limit = 30, windowSeconds = 3600)
    @Operation(summary = "Pune o întrebare despre produs")
    public ProductQuestionService.QuestionView ask(@PathVariable String id, @RequestBody(required = false) TextRequest body) {
        return qa.ask(currentUser.requireId(), id, body == null ? null : body.body());
    }

    @PostMapping("/questions/{questionId}/answers")
    @ResponseStatus(HttpStatus.CREATED)
    @RateLimit(name = "qa-write", limit = 30, windowSeconds = 3600)
    @Operation(summary = "Răspunde la o întrebare (răspunsurile administratorilor sunt marcate oficiale)")
    public ProductQuestionService.AnswerView answer(@PathVariable String questionId,
                                                    @RequestBody(required = false) TextRequest body) {
        return qa.answer(currentUser.requireId(), currentUser.hasAdminAccess(), questionId, body == null ? null : body.body());
    }

    @DeleteMapping("/questions/{questionId}")
    @Operation(summary = "Șterge propria întrebare")
    public Map<String, Object> deleteQuestion(@PathVariable String questionId) {
        return qa.deleteQuestion(currentUser.requireId(), questionId);
    }

    @DeleteMapping("/answers/{answerId}")
    @Operation(summary = "Șterge propriul răspuns")
    public Map<String, Object> deleteAnswer(@PathVariable String answerId) {
        return qa.deleteAnswer(currentUser.requireId(), answerId);
    }

    @PostMapping("/answers/{answerId}/helpful")
    @RateLimit(name = "qa-helpful", limit = 60, windowSeconds = 3600)
    @Operation(summary = "Marchează / demarchează un răspuns ca util")
    public Map<String, Object> helpful(@PathVariable String answerId) {
        return qa.toggleHelpful(currentUser.requireId(), answerId);
    }

    @PostMapping("/questions/{questionId}/report")
    @RateLimit(name = "qa-report", limit = 20, windowSeconds = 3600)
    @Operation(summary = "Raportează o întrebare unui moderator")
    public Map<String, Object> reportQuestion(@PathVariable String questionId, @RequestBody(required = false) ReportRequest body) {
        return qa.report(currentUser.requireId(), true, questionId, body == null ? null : body.reason());
    }

    @PostMapping("/answers/{answerId}/report")
    @RateLimit(name = "qa-report", limit = 20, windowSeconds = 3600)
    @Operation(summary = "Raportează un răspuns unui moderator")
    public Map<String, Object> reportAnswer(@PathVariable String answerId, @RequestBody(required = false) ReportRequest body) {
        return qa.report(currentUser.requireId(), false, answerId, body == null ? null : body.reason());
    }
}
