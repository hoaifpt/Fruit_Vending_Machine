package com.fruitmachine.backend.machine.kiosk.service;

import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.machine.kiosk.dto.KioskIdentityResponse;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.security.kiosk.AuthenticatedKiosk;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@PreAuthorize("hasRole('KIOSK')")
public class KioskIdentityService {
    private final MachineRepository machines;
    private final com.fruitmachine.backend.machine.kiosk.repository.KioskCredentialRepository credentials;
    private final com.fruitmachine.backend.media.service.MediaService media;

    @Transactional(readOnly = true)
    public KioskIdentityResponse identity(AuthenticatedKiosk kiosk) {
        var machine = machines.findById(kiosk.machineId()).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        // Issue #78: the setup screen verifies a stored key with its credential metadata.
        var credential = credentials.findById(kiosk.credentialId()).orElse(null);
        return new KioskIdentityResponse(machine.getId(), machine.getCode(), machine.getName(), machine.getStatus(), kiosk.credentialId(),
                credential == null ? null : credential.getDeviceLabel(), credential == null ? null : credential.getIssuedVia(),
                media.publicUrl(machine.getImageMedia()), media.thumbnailUrl(machine.getImageMedia()));
    }
}
