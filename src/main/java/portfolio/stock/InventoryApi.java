package portfolio.stock;

import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class InventoryApi {
    record HoldRequest(String sku, int quantity, int ttlSeconds) {}

    private final StockService service;

    InventoryApi(StockService service) {
        this.service = service;
    }

    @PutMapping("/holds/{order}")
    ResponseEntity<StockService.Hold> create(@PathVariable String order, @RequestBody HoldRequest input) {
        var key = token(order);
        var sku = token(input.sku());
        if (input.quantity() < 1 || input.quantity() > 100_000 || input.ttlSeconds() < 1 || input.ttlSeconds() > 3600) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid quantity or TTL");
        }
        try {
            var result = service.create(key, sku, input.quantity(), input.ttlSeconds());
            return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.hold());
        } catch (DuplicateKeyException race) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order ID already used", race);
        }
    }

    @GetMapping("/holds/{order}")
    StockService.Hold get(@PathVariable String order) {
        return service.get(token(order));
    }

    @PostMapping("/holds/{order}/confirm")
    ResponseEntity<StockService.Hold> confirm(@PathVariable String order) {
        var result = service.finish(token(order), StockService.State.CONFIRMED);
        return ResponseEntity.status(result.state() == StockService.State.CONFIRMED ? HttpStatus.OK : HttpStatus.CONFLICT)
            .body(result);
    }

    @DeleteMapping("/holds/{order}")
    ResponseEntity<StockService.Hold> release(@PathVariable String order) {
        var result = service.finish(token(order), StockService.State.CANCELLED);
        return ResponseEntity.status(result.state() == StockService.State.CONFIRMED ? HttpStatus.CONFLICT : HttpStatus.OK)
            .body(result);
    }

    @GetMapping("/stock/{sku}")
    List<StockService.Stock> stock(@PathVariable String sku) {
        return service.stock(token(sku));
    }

    @Scheduled(fixedDelayString = "${inventory.sweep-ms:5000}")
    void sweep() {
        for (String sku : service.skusWithExpirations()) {
            service.stock(sku);
        }
    }

    private static String token(String text) {
        if (text == null || !text.matches("[A-Z0-9][A-Z0-9-]{0,31}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid identifier");
        }
        return text;
    }
}
