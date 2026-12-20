package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.BedRequest;
import com.curamatrix.hsm.dto.request.RoomRequest;
import com.curamatrix.hsm.dto.request.WardRequest;
import com.curamatrix.hsm.dto.response.BedResponse;
import com.curamatrix.hsm.dto.response.RoomResponse;
import com.curamatrix.hsm.dto.response.WardResponse;
import com.curamatrix.hsm.entity.Bed;
import com.curamatrix.hsm.entity.Room;
import com.curamatrix.hsm.entity.Ward;
import com.curamatrix.hsm.enums.BedStatus;
import com.curamatrix.hsm.enums.BedType;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.BedRepository;
import com.curamatrix.hsm.repository.RoomRepository;
import com.curamatrix.hsm.repository.WardRepository;
import com.curamatrix.hsm.security.SecurityAccessHelper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class BedManagementService {

    private final WardRepository wardRepository;
    private final RoomRepository roomRepository;
    private final BedRepository bedRepository;
    private final CatalogResolverService catalogResolver;

    // --- Ward Logic ---
    
    @Transactional
    public WardResponse createWard(WardRequest request) {
        Long tenantId = TenantContext.getTenantId();
        
        // Optional uniqueness check (omitted for brevity, handled by DB constraint)
        Ward ward = Ward.builder()
                .name(request.getName())
                .floor(request.getFloor())
                .description(request.getDescription())
                .build();
        ward.setTenantId(tenantId);
        ward = wardRepository.save(ward);
        return mapToResponse(ward, false);
    }

    @Transactional
    public WardResponse updateWard(Long id, WardRequest request) {
        Long tenantId = TenantContext.getTenantId();
        Ward ward = wardRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward", "id", id));
        if (!tenantId.equals(ward.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Ward does not belong to your hospital.");
        }
        ward.setName(request.getName().trim());
        ward.setFloor(request.getFloor() != null ? request.getFloor().trim() : null);
        ward.setDescription(request.getDescription() != null ? request.getDescription().trim() : null);
        return mapToResponse(wardRepository.save(ward), false);
    }

    @Transactional
    public void deleteWard(Long id) {
        Long tenantId = TenantContext.getTenantId();
        Ward ward = wardRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ward", "id", id));
        if (!tenantId.equals(ward.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Ward does not belong to your hospital.");
        }
        List<Room> rooms = roomRepository.findByWardIdAndTenantId(id, tenantId);
        List<Bed> allTenantBeds = bedRepository.findByTenantId(tenantId);
        Set<Long> roomIds = rooms.stream().map(Room::getId).collect(Collectors.toSet());
        List<Bed> wardBeds = allTenantBeds.stream()
                .filter(b -> b.getRoom() != null && roomIds.contains(b.getRoom().getId()))
                .collect(Collectors.toList());
        boolean hasOccupied = wardBeds.stream().anyMatch(b -> b.getStatus() == BedStatus.OCCUPIED);
        if (hasOccupied) {
            throw new IllegalStateException("Cannot delete ward while one or more beds are occupied. Transfer or discharge patients first.");
        }
        if (!wardBeds.isEmpty()) {
            bedRepository.deleteAll(wardBeds);
        }
        if (!rooms.isEmpty()) {
            roomRepository.deleteAll(rooms);
        }
        wardRepository.delete(ward);
    }

    @Transactional(readOnly = true)
    public List<WardResponse> getAllWards(boolean includeHierarchy) {
        Long tenantId = TenantContext.getTenantId();
        List<Ward> wards = wardRepository.findByTenantId(tenantId);
        
        if (!includeHierarchy) {
            return wards.stream().map(w -> mapToResponse(w, false)).collect(Collectors.toList());
        }

        // Preload everything to eliminate ALL database queries (0 N+1 queries!)
        List<Room> allRooms = roomRepository.findByTenantId(tenantId);
        List<Bed> allBeds = bedRepository.findByTenantId(tenantId);

        Map<Long, List<Room>> roomsByWardId = allRooms.stream()
                .filter(r -> r.getWard() != null)
                .collect(Collectors.groupingBy(r -> r.getWard().getId()));

        Map<Long, List<Bed>> bedsByRoomId = allBeds.stream()
                .filter(b -> b.getRoom() != null)
                .collect(Collectors.groupingBy(b -> b.getRoom().getId()));

        List<WardResponse> responses = new ArrayList<>();
        for (Ward ward : wards) {
            List<RoomResponse> roomResponses = new ArrayList<>();
            List<Room> wardRooms = roomsByWardId.getOrDefault(ward.getId(), Collections.emptyList());
            
            for (Room room : wardRooms) {
                List<Bed> roomBeds = bedsByRoomId.getOrDefault(room.getId(), Collections.emptyList());
                List<BedResponse> bedResponses = new ArrayList<>();
                
                for (Bed bed : roomBeds) {
                    BigDecimal dailyPrice = null;
                    if (room.getRoomType() != null) {
                        try {
                            dailyPrice = catalogResolver.resolveBedCharge(room.getRoomType(), tenantId).getPrice();
                        } catch (Exception e) {
                            log.debug("No bed charge configured for room type {}: {}", room.getRoomType(), e.getMessage());
                        }
                    }
                    
                    bedResponses.add(BedResponse.builder()
                            .id(bed.getId())
                            .bedNumber(bed.getBedNumber())
                            .roomId(room.getId())
                            .roomNumber(room.getRoomNumber())
                            .wardId(ward.getId())
                            .wardName(ward.getName())
                            .status(bed.getStatus())
                            .roomType(room.getRoomType() != null ? room.getRoomType().name() : null)
                            .dailyPrice(dailyPrice)
                            .build());
                }
                
                roomResponses.add(RoomResponse.builder()
                        .id(room.getId())
                        .roomNumber(room.getRoomNumber())
                        .wardId(ward.getId())
                        .wardName(ward.getName())
                        .roomType(room.getRoomType())
                        .amenities(room.getAmenities())
                        .beds(bedResponses)
                        .build());
            }
            
            responses.add(WardResponse.builder()
                    .id(ward.getId())
                    .name(ward.getName())
                    .floor(ward.getFloor())
                    .description(ward.getDescription())
                    .rooms(roomResponses)
                    .build());
        }
        return responses;
    }

    // --- Room Logic ---

    @Transactional
    public RoomResponse createRoom(RoomRequest request) {
        Long tenantId = TenantContext.getTenantId();
        Ward ward = wardRepository.findById(request.getWardId())
                .orElseThrow(() -> new ResourceNotFoundException("Ward", "id", request.getWardId()));
        if (!tenantId.equals(ward.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Ward does not belong to your hospital.");
        }

        Room room = Room.builder()
                .roomNumber(request.getRoomNumber())
                .ward(ward)
                .roomType(request.getRoomType())
                .amenities(request.getAmenities())
                .build();
        room.setTenantId(tenantId);
        room = roomRepository.save(room);
        return mapToResponse(room, false);
    }

    @Transactional
    public RoomResponse updateRoom(Long id, RoomRequest request) {
        Long tenantId = TenantContext.getTenantId();
        Room room = roomRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Room", "id", id));
        if (!tenantId.equals(room.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Room does not belong to your hospital.");
        }
        if (request.getWardId() != null && !request.getWardId().equals(room.getWard().getId())) {
            Ward newWard = wardRepository.findById(request.getWardId())
                    .orElseThrow(() -> new ResourceNotFoundException("Ward", "id", request.getWardId()));
            if (!tenantId.equals(newWard.getTenantId())) {
                throw new org.springframework.security.access.AccessDeniedException("Ward does not belong to your hospital.");
            }
            room.setWard(newWard);
        }
        room.setRoomNumber(request.getRoomNumber().trim());
        room.setRoomType(request.getRoomType());
        room.setAmenities(request.getAmenities() != null ? request.getAmenities().trim() : null);
        return mapToResponse(roomRepository.save(room), false);
    }

    @Transactional
    public void deleteRoom(Long id) {
        Long tenantId = TenantContext.getTenantId();
        Room room = roomRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Room", "id", id));
        if (!tenantId.equals(room.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Room does not belong to your hospital.");
        }
        List<Bed> roomBeds = bedRepository.findByTenantId(tenantId).stream()
                .filter(b -> b.getRoom() != null && id.equals(b.getRoom().getId()))
                .collect(Collectors.toList());
        boolean hasOccupied = roomBeds.stream().anyMatch(b -> b.getStatus() == BedStatus.OCCUPIED);
        if (hasOccupied) {
            throw new IllegalStateException("Cannot delete room while one or more beds are occupied. Transfer or discharge patients first.");
        }
        if (!roomBeds.isEmpty()) {
            bedRepository.deleteAll(roomBeds);
        }
        roomRepository.delete(room);
    }

    public List<RoomResponse> getRoomsByWard(Long wardId) {
        Long tenantId = TenantContext.getTenantId();
        return roomRepository.findByWardIdAndTenantId(wardId, tenantId).stream()
                .map(r -> mapToResponse(r, false))
                .collect(Collectors.toList());
    }

    // --- Bed Logic ---

    @Transactional
    public BedResponse createBed(BedRequest request) {
        Long tenantId = TenantContext.getTenantId();
        Room room = roomRepository.findById(request.getRoomId())
                .orElseThrow(() -> new ResourceNotFoundException("Room", "id", request.getRoomId()));
        if (!tenantId.equals(room.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Room does not belong to your hospital.");
        }

        Bed bed = Bed.builder()
                .bedNumber(request.getBedNumber())
                .room(room)
                .status(request.getStatus())
                .build();
        bed.setTenantId(tenantId);
        bed = bedRepository.save(bed);
        return mapToResponse(bed);
    }

    @Transactional
    public BedResponse updateBed(Long id, BedRequest request) {
        Long tenantId = TenantContext.getTenantId();
        Bed bed = bedRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", id));
        if (!tenantId.equals(bed.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Bed does not belong to your hospital.");
        }
        if (request.getRoomId() != null && !request.getRoomId().equals(bed.getRoom().getId())) {
            Room newRoom = roomRepository.findById(request.getRoomId())
                    .orElseThrow(() -> new ResourceNotFoundException("Room", "id", request.getRoomId()));
            if (!tenantId.equals(newRoom.getTenantId())) {
                throw new org.springframework.security.access.AccessDeniedException("Room does not belong to your hospital.");
            }
            bed.setRoom(newRoom);
        }
        bed.setBedNumber(request.getBedNumber().trim());
        if (request.getStatus() != null && bed.getStatus() != BedStatus.OCCUPIED) {
            bed.setStatus(request.getStatus());
        }
        return mapToResponse(bedRepository.save(bed));
    }

    @Transactional
    public void deleteBed(Long id) {
        Long tenantId = TenantContext.getTenantId();
        Bed bed = bedRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", id));
        if (!tenantId.equals(bed.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Bed does not belong to your hospital.");
        }
        if (bed.getStatus() == BedStatus.OCCUPIED) {
            throw new IllegalStateException("Cannot delete an occupied bed. Transfer or discharge the patient first.");
        }
        bedRepository.delete(bed);
    }

    @Transactional
    public BedResponse updateBedStatus(Long id, com.curamatrix.hsm.enums.BedStatus status) {
        Long tenantId = TenantContext.getTenantId();
        Bed bed = bedRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", id));
        if (!tenantId.equals(bed.getTenantId())) {
            throw new org.springframework.security.access.AccessDeniedException("Bed does not belong to your hospital.");
        }
        bed.setStatus(status);
        return mapToResponse(bedRepository.save(bed));
    }

    @Transactional(readOnly = true)
    public List<BedResponse> getAvailableBeds(Long wardId, com.curamatrix.hsm.enums.BedType roomType) {
        Long tenantId = TenantContext.getTenantId();
        return bedRepository.findAvailableBeds(tenantId, wardId, roomType)
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    // --- Stats ---

    @Transactional(readOnly = true)
    public Map<String, Object> getBedStats() {
        Long tenantId = TenantContext.getTenantId();
        List<Bed> allBeds = bedRepository.findByTenantId(tenantId);
        List<Ward> allWards = wardRepository.findByTenantId(tenantId);
        Map<Long, Long> roomCountByWard = roomRepository.findByTenantId(tenantId).stream()
                .filter(r -> r.getWard() != null)
                .collect(Collectors.groupingBy(r -> r.getWard().getId(), Collectors.counting()));

        long total = allBeds.size();
        long available = allBeds.stream().filter(b -> b.getStatus() == BedStatus.AVAILABLE).count();
        long occupied = allBeds.stream().filter(b -> b.getStatus() == BedStatus.OCCUPIED).count();
        long cleaning = allBeds.stream().filter(b -> b.getStatus() == BedStatus.CLEANING).count();
        long maintenance = allBeds.stream().filter(b -> b.getStatus() == BedStatus.MAINTENANCE).count();

        // Ward breakdown
        List<Map<String, Object>> wardBreakdown = new ArrayList<>();
        for (Ward ward : allWards) {
            List<Bed> wardBeds = allBeds.stream()
                    .filter(b -> b.getRoom().getWard().getId().equals(ward.getId()))
                    .collect(Collectors.toList());

            long wTotal = wardBeds.size();
            long wAvail = wardBeds.stream().filter(b -> b.getStatus() == BedStatus.AVAILABLE).count();
            long wOccup = wardBeds.stream().filter(b -> b.getStatus() == BedStatus.OCCUPIED).count();
            long wClean = wardBeds.stream().filter(b -> b.getStatus() == BedStatus.CLEANING).count();
            long wMaint = wardBeds.stream().filter(b -> b.getStatus() == BedStatus.MAINTENANCE).count();

            long roomCount = roomCountByWard.getOrDefault(ward.getId(), 0L);

            Map<String, Object> wd = new LinkedHashMap<>();
            wd.put("wardId", ward.getId());
            wd.put("wardName", ward.getName());
            wd.put("floor", ward.getFloor());
            wd.put("rooms", roomCount);
            wd.put("total", wTotal);
            wd.put("available", wAvail);
            wd.put("occupied", wOccup);
            wd.put("cleaning", wClean);
            wd.put("maintenance", wMaint);
            wardBreakdown.add(wd);
        }

        // Room-type breakdown
        Map<String, List<Bed>> byType = allBeds.stream()
                .collect(Collectors.groupingBy(b -> b.getRoom().getRoomType().name()));

        List<Map<String, Object>> roomTypeBreakdown = new ArrayList<>();
        for (Map.Entry<String, List<Bed>> entry : byType.entrySet()) {
            List<Bed> typeBeds = entry.getValue();
            long tAvail = typeBeds.stream().filter(b -> b.getStatus() == BedStatus.AVAILABLE).count();
            long tOccup = typeBeds.stream().filter(b -> b.getStatus() == BedStatus.OCCUPIED).count();
            BigDecimal avgPrice = BigDecimal.ZERO;
            if (!typeBeds.isEmpty()) {
                avgPrice = avgPrice.divide(BigDecimal.valueOf(typeBeds.size()), 2, RoundingMode.HALF_UP);
            }

            Map<String, Object> td = new LinkedHashMap<>();
            td.put("roomType", entry.getKey());
            td.put("total", (long) typeBeds.size());
            td.put("available", tAvail);
            td.put("occupied", tOccup);
            td.put("avgDailyPrice", avgPrice);
            roomTypeBreakdown.add(td);
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalBeds", total);
        stats.put("available", available);
        stats.put("occupied", occupied);
        stats.put("cleaning", cleaning);
        stats.put("maintenance", maintenance);
        stats.put("totalWards", (long) allWards.size());
        stats.put("wardBreakdown", wardBreakdown);
        stats.put("roomTypeBreakdown", roomTypeBreakdown);
        return stats;
    }

    // --- Mapping ---

    private WardResponse mapToResponse(Ward ward, boolean includeHierarchy) {
        WardResponse.WardResponseBuilder builder = WardResponse.builder()
                .id(ward.getId())
                .name(ward.getName())
                .floor(ward.getFloor())
                .description(ward.getDescription());

        if (includeHierarchy) {
            Long tenantId = TenantContext.getTenantId();
            List<RoomResponse> rooms = roomRepository.findByWardIdAndTenantId(ward.getId(), tenantId)
                    .stream()
                    .map(r -> mapToResponse(r, true))
                    .collect(Collectors.toList());
            builder.rooms(rooms);
        }
        return builder.build();
    }

    private RoomResponse mapToResponse(Room room, boolean includeHierarchy) {
        RoomResponse.RoomResponseBuilder builder = RoomResponse.builder()
                .id(room.getId())
                .roomNumber(room.getRoomNumber())
                .wardId(room.getWard().getId())
                .wardName(room.getWard().getName())
                .roomType(room.getRoomType())
                .amenities(room.getAmenities());

        if (includeHierarchy) {
            Long tenantId = TenantContext.getTenantId();
            List<BedResponse> beds = bedRepository.findByRoomIdAndTenantId(room.getId(), tenantId)
                    .stream()
                    .map(b -> mapToResponse(b, room))
                    .collect(Collectors.toList());
            builder.beds(beds);
        }
        return builder.build();
    }

    private BedResponse mapToResponse(Bed bed) {
        return mapToResponse(bed, bed.getRoom());
    }

    private BedResponse mapToResponse(Bed bed, Room room) {
        Long tenantId = TenantContext.getTenantId();
        String roomTypeName = room.getRoomType() != null ? room.getRoomType().name() : null;

        // Look up daily price from Service Catalog
        BigDecimal dailyPrice = null;
        if (room.getRoomType() != null) {
            try {
                dailyPrice = catalogResolver.resolveBedCharge(room.getRoomType(), tenantId).getPrice();
            } catch (Exception e) {
                log.debug("No bed charge configured for room type {}: {}", roomTypeName, e.getMessage());
            }
        }

        return BedResponse.builder()
                .id(bed.getId())
                .bedNumber(bed.getBedNumber())
                .roomId(room.getId())
                .roomNumber(room.getRoomNumber())
                .wardId(room.getWard().getId())
                .wardName(room.getWard().getName())
                .status(bed.getStatus())
                .roomType(roomTypeName)
                .dailyPrice(dailyPrice)
                .build();
    }
}

