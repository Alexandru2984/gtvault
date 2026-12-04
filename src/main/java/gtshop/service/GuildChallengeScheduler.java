package gtshop.service;

import gtshop.util.SafeLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Verificare orara: inchide saptamanile terminate si pregateste provocarile saptamanii curente. */
@Component
public class GuildChallengeScheduler {
    private static final Logger log = LoggerFactory.getLogger(GuildChallengeScheduler.class);
    private final GuildChallengeService challenges;

    public GuildChallengeScheduler(GuildChallengeService challenges) {
        this.challenges = challenges;
    }

    @Scheduled(cron = "0 9 * * * *")
    public void run() {
        try {
            int closed = challenges.closeFinished();
            if (closed > 0) {
                log.info("Saptamani de provocari inchise: {}", closed);
            }
        } catch (RuntimeException e) {
            SafeLog.failure(log, "Inchiderea provocarilor de breasla a esuat; se reia la urmatoarea verificare", e);
        }
        try {
            challenges.ensureCurrentWeek();
        } catch (RuntimeException e) {
            SafeLog.failure(log, "Provocarile saptamanii curente nu au putut fi create", e);
        }
    }
}
