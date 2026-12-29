package gtshop.controller;

import gtshop.security.CurrentUser;
import gtshop.security.RateLimit;
import gtshop.service.CatalogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rewards")
@Tag(name = "Rewards", description = "Catalogul public de recompense")
public class RewardController {
    private final CatalogService catalog;
    private final CurrentUser currentUser;

    public RewardController(CatalogService catalog, CurrentUser currentUser) {
        this.catalog = catalog;
        this.currentUser = currentUser;
    }

    @GetMapping
    @Operation(summary = "Catalog: q (căutare), category, sort = featured | price_asc | price_desc | new | popular, inStock")
    public Map<String, Object> list(@RequestParam(required = false) String q,
                                    @RequestParam(required = false) String search,
                                    @RequestParam(required = false) String category,
                                    @RequestParam(defaultValue = "featured") String sort,
                                    @RequestParam(defaultValue = "false") boolean inStock) {
        return catalog.list(q != null ? q : search, category, sort, inStock);
    }

    @GetMapping("/collections")
    @RateLimit(name = "catalog-collections", limit = 120, windowSeconds = 60, scope = RateLimit.Scope.IP)
    @Operation(summary = "Colecții tematice de premii și recomandări personalizate explicate")
    public Map<String, Object> collections() {
        return catalog.collections(currentUser.optionalId());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Detaliile unui produs și produse similare")
    public Map<String, Object> get(@PathVariable String id) {
        return catalog.get(id);
    }
}
