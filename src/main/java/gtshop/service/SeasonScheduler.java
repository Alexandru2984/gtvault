package gtshop.service;

import gtshop.util.SafeLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Verificare orara a sezoanelor terminate, prin proxy-ul tranzactional al serviciului. */
@Component
public class SeasonScheduler {
    private static final Logger log = LoggerFactory.getLogger(SeasonScheduler.class);
    private final SeasonService seasons;

    public SeasonScheduler(SeasonService seasons) {
        this.seasons = seasons;
    }

    @Scheduled(cron = "0 7 * * * *")
    public void closeFinishedSeasons() {
        try {
            int closed = seasons.closeFinished();
            if (closed > 0) {
                log.info("Sezoane inchise: {}", closed);
            }
        } catch (RuntimeException e) {
            SafeLog.failure(log, "Inchiderea sezonului a esuat; se reia la urmatoarea verificare", e);
        }
    }
}
