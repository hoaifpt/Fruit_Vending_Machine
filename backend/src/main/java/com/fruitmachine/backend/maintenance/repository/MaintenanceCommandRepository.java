package com.fruitmachine.backend.maintenance.repository;

import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommand;
import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MaintenanceCommandRepository extends JpaRepository<MaintenanceCommand, UUID>, JpaSpecificationExecutor<MaintenanceCommand> {

    @Override
    @EntityGraph(attributePaths = {"machine", "slot", "targetItem", "targetItem.batch", "targetItem.batch.product", "requestedBy", "reconciledBy"})
    Page<MaintenanceCommand> findAll(Specification<MaintenanceCommand> specification, Pageable pageable);

    @EntityGraph(attributePaths = {"machine", "slot", "targetItem", "targetItem.batch", "targetItem.batch.product", "requestedBy", "reconciledBy"})
    @Query("select c from MaintenanceCommand c where c.id = :id")
    Optional<MaintenanceCommand> findDetailsById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from MaintenanceCommand c where c.id = :id")
    Optional<MaintenanceCommand> findForUpdateById(@Param("id") UUID id);

    /** Unlocked routing read for a machine report: id, machine and operation never change. */
    interface Route {
        UUID getId(); UUID getMachineId(); String getMachineCode(); com.fruitmachine.backend.maintenance.enums.MaintenanceOperation getOperation();
    }

    @Query("select c.id as id, c.machineId as machineId, m.code as machineCode, c.operation as operation from MaintenanceCommand c join c.machine m where c.commandCode = :code")
    Optional<Route> findRouteByCommandCode(@Param("code") String code);

    @Query("select c.machineId from MaintenanceCommand c where c.id = :id")
    Optional<UUID> findMachineIdById(@Param("id") UUID id);

    Optional<MaintenanceCommand> findByRequestedByIdAndIdempotencyKey(UUID requestedBy, String idempotencyKey);

    boolean existsByMachineIdAndStatusIn(UUID machineId, Collection<MaintenanceCommandStatus> statuses);

    boolean existsByCommandCode(String commandCode);

    @Query("select c.id from MaintenanceCommand c where c.status in :statuses order by c.createdAt, c.id")
    List<UUID> findIdsByStatusIn(@Param("statuses") Collection<MaintenanceCommandStatus> statuses, Pageable limit);

    /** Issue #118: accepted commands of the slot among {@code operations}, the latest first (the open a close finishes). */
    @Query("select c from MaintenanceCommand c where c.slotId = :slotId and c.operation in :operations and c.acceptedAt is not null order by c.createdAt desc, c.id desc")
    List<MaintenanceCommand> findAccepted(@Param("slotId") UUID slotId, @Param("operations") Collection<MaintenanceOperation> operations, Pageable limit);

    /** Issue #118: the closes that took effect (COMPLETED, or RECONCILED DONE) after this open, so a late result does not open the gate again. */
    @Query("""
            select c.operation from MaintenanceCommand c, MaintenanceCommand o where o.id = :openId and c.slotId = o.slotId and c.operation in :closes
              and (c.createdAt > o.createdAt or c.parentCommandId = o.id)
              and (c.status = com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus.COMPLETED
                   or (c.status = com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus.RECONCILED
                       and c.reconciliationOutcome = com.fruitmachine.backend.maintenance.enums.ReconciliationOutcome.DONE))""")
    List<MaintenanceOperation> findClosesAfter(@Param("openId") UUID openId, @Param("closes") Collection<MaintenanceOperation> closes);

    /** Issue #93: commands done for these tasks, oldest first. */
    @Query("select c from MaintenanceCommand c where c.taskId in :taskIds order by c.createdAt, c.id")
    List<MaintenanceCommand> findByTaskIds(@Param("taskIds") Collection<UUID> taskIds);

    /** Issue #125: bowls the sensor counted while closing the lower gate of the column under the work order (booked commands); null when none reported. */
    @Query("""
            select sum(c.bowlCount) from MaintenanceCommand c where c.slotId = :slotId and c.workOrderId = :workOrderId and c.bowlCount is not null
              and c.operation in (com.fruitmachine.backend.maintenance.enums.MaintenanceOperation.CLOSE_LOWER, com.fruitmachine.backend.maintenance.enums.MaintenanceOperation.CLOSE_ALL)
              and (c.status = com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus.COMPLETED
                   or (c.status = com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus.RECONCILED
                       and c.reconciliationOutcome = com.fruitmachine.backend.maintenance.enums.ReconciliationOutcome.DONE))""")
    Integer sumSensorCount(@Param("slotId") UUID slotId, @Param("workOrderId") UUID workOrderId);

    /** Issue #125: the operation of the last close of the column under the work order that took effect. */
    @Query("""
            select c.operation from MaintenanceCommand c where c.slotId = :slotId and c.workOrderId = :workOrderId
              and c.operation in (com.fruitmachine.backend.maintenance.enums.MaintenanceOperation.CLOSE_LOWER, com.fruitmachine.backend.maintenance.enums.MaintenanceOperation.CLOSE_UPPER,
                  com.fruitmachine.backend.maintenance.enums.MaintenanceOperation.CLOSE_ALL)
              and (c.status = com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus.COMPLETED
                   or (c.status = com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus.RECONCILED
                       and c.reconciliationOutcome = com.fruitmachine.backend.maintenance.enums.ReconciliationOutcome.DONE))
            order by c.createdAt desc, c.id desc""")
    List<MaintenanceOperation> lastBookedClose(@Param("slotId") UUID slotId, @Param("workOrderId") UUID workOrderId, Pageable limit);
}
