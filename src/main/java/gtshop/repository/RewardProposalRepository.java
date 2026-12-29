package gtshop.repository;

import gtshop.model.RewardProposal;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface RewardProposalRepository extends JpaRepository<RewardProposal, String> {
    List<RewardProposal> findAllByOrderByVotesCountDescCreatedAtDesc();

    List<RewardProposal> findAllByOrderByCreatedAtDesc();

    @Query("select p from RewardProposal p join fetch p.user u where u.banned = false order by p.votesCount desc, p.createdAt desc")
    List<RewardProposal> findPublicTop(org.springframework.data.domain.Pageable pageable);

    @Query("select p from RewardProposal p join fetch p.user u where u.banned = false order by p.createdAt desc")
    List<RewardProposal> findPublicNewest(org.springframework.data.domain.Pageable pageable);

    long countByUserId(String userId);

    @Query("select count(p) > 0 from RewardProposal p where lower(p.title) = lower(:title) and p.status <> 'REJECTED'")
    boolean existsActiveWithTitle(@Param("title") String title);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from RewardProposal p where p.id = :id")
    Optional<RewardProposal> findByIdForUpdate(@Param("id") String id);
}
