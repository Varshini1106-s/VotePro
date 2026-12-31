package com.voting.votingportal.admin;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class CandidateSymbolService {
    private static final long MAX_SYMBOL_BYTES = 512 * 1024;
    private static final long MAX_PHOTO_BYTES = 2 * 1024 * 1024;
    private static final Path UPLOAD_ROOT = Paths.get("uploads");

    private final CandidateRepository candidates;
    private final SymbolRepository symbols;
    private final SymbolAllocationRepository allocations;
    private final BallotRepository ballots;
    private final ElectionService electionService;
    private final AuditService audit;

    public CandidateSymbolService(CandidateRepository candidates,
                                  SymbolRepository symbols,
                                  SymbolAllocationRepository allocations,
                                  BallotRepository ballots,
                                  ElectionService electionService,
                                  AuditService audit) {
        this.candidates = candidates;
        this.symbols = symbols;
        this.allocations = allocations;
        this.ballots = ballots;
        this.electionService = electionService;
        this.audit = audit;
    }

    public Map<String, Object> listCandidates(Long electionId, String q, Boolean active, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(0, page), Math.min(50, Math.max(1, size)));
        Page<Candidate> result = candidates.search(electionId, q, active, pageable);
        Map<Long, Symbol> symbolMap = new HashMap<>();
        symbols.findAll().forEach(s -> symbolMap.put(s.getSymbolId(), s));

        List<Map<String, Object>> items = new ArrayList<>();
        for (Candidate c : result.getContent()) {
            long votesCast = ballots.countByElectionIdAndCandidateId(electionId, c.getCandidateId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("candidateId", c.getCandidateId());
            row.put("electionId", c.getElectionId());
            row.put("name", c.getName());
            row.put("party", c.getParty());
            row.put("description", c.getDescription());
            row.put("photoUrl", c.getPhotoUrl());
            row.put("symbolId", c.getSymbolId());
            row.put("displayOrder", c.getDisplayOrder());
            row.put("active", c.isActive());
            row.put("hasBallots", votesCast > 0);
            if (c.getSymbolId() != null && symbolMap.containsKey(c.getSymbolId())) {
                Symbol s = symbolMap.get(c.getSymbolId());
                row.put("symbolName", s.getName());
                row.put("symbolCode", s.getCode());
                row.put("symbolSvg", s.getIconSvg());
                row.put("symbolImage", s.getImagePath());
            }
            items.add(row);
        }
        return Map.of(
                "items", items,
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "page", result.getNumber()
        );
    }

    @Transactional
    public Candidate createCandidate(AdminUser actor, Long electionId, Map<String, Object> body) {
        Election election = electionService.getRequired(electionId);
        if (electionService.isLockedForConfigChanges(election)) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_LOCKED",
                    "Cannot add candidates once polling has opened.");
        }
        String name = trimOrNull(body.get("name"));
        String party = trimOrNull(body.get("party"));
        if (name == null || name.length() < 2 || name.length() > 100) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_NAME", "Candidate name must be 2–100 characters.");
        }
        if (party == null || party.length() < 2 || party.length() > 100) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_PARTY", "Party/affiliation must be 2–100 characters.");
        }
        Candidate c = new Candidate();
        c.setElectionId(electionId);
        c.setName(name);
        c.setParty(party);
        c.setDescription(trimOrNull(body.get("description")));
        c.setDisplayOrder(body.get("displayOrder") != null ? Integer.parseInt(String.valueOf(body.get("displayOrder"))) : 1);
        c.setActive(body.get("active") == null || Boolean.parseBoolean(String.valueOf(body.get("active"))));
        Candidate saved = candidates.save(c);
        if (body.get("symbolId") != null && !String.valueOf(body.get("symbolId")).isBlank()) {
            assignSymbol(actor, saved.getCandidateId(), Long.parseLong(String.valueOf(body.get("symbolId"))));
        }
        audit.logAdmin(actor, "CANDIDATE_CREATED", "CANDIDATE", String.valueOf(saved.getCandidateId()),
                "Created candidate \"" + saved.getName() + "\" for election #" + electionId + ".");
        return saved;
    }

    @Transactional
    public Candidate updateCandidate(AdminUser actor, Long candidateId, Map<String, Object> body) {
        Candidate c = candidates.findById(candidateId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Candidate not found."));
        Election election = electionService.getRequired(c.getElectionId());
        if (electionService.isLockedForConfigChanges(election)) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_LOCKED",
                    "Cannot modify candidates once polling has opened.");
        }
        if (ballots.countByElectionIdAndCandidateId(c.getElectionId(), candidateId) > 0) {
            throw new AdminException(HttpStatus.CONFLICT, "CANDIDATE_HAS_BALLOTS",
                    "Candidates associated with submitted ballots cannot be modified.");
        }
        if (body.containsKey("name")) {
            String name = trimOrNull(body.get("name"));
            if (name == null || name.length() < 2 || name.length() > 100) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_NAME", "Candidate name must be 2–100 characters.");
            }
            c.setName(name);
        }
        if (body.containsKey("party")) {
            String party = trimOrNull(body.get("party"));
            if (party == null || party.length() < 2 || party.length() > 100) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_PARTY", "Party/affiliation must be 2–100 characters.");
            }
            c.setParty(party);
        }
        if (body.containsKey("description")) c.setDescription(trimOrNull(body.get("description")));
        if (body.containsKey("displayOrder")) c.setDisplayOrder(Integer.parseInt(String.valueOf(body.get("displayOrder"))));
        if (body.containsKey("active")) c.setActive(Boolean.parseBoolean(String.valueOf(body.get("active"))));
        Candidate saved = candidates.save(c);
        audit.logAdmin(actor, "CANDIDATE_UPDATED", "CANDIDATE", String.valueOf(candidateId),
                "Updated candidate \"" + saved.getName() + "\".");
        return saved;
    }

    @Transactional
    public void deleteCandidate(AdminUser actor, Long candidateId) {
        Candidate c = candidates.findById(candidateId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Candidate not found."));
        Election election = electionService.getRequired(c.getElectionId());
        if (electionService.isLockedForConfigChanges(election)) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_LOCKED",
                    "Cannot delete candidates once polling has opened.");
        }
        if (ballots.countByElectionIdAndCandidateId(c.getElectionId(), candidateId) > 0
                || ballots.countByElectionIdAndCandidate(c.getElectionId(), c.getName()) > 0) {
            throw new AdminException(HttpStatus.CONFLICT, "CANDIDATE_HAS_BALLOTS",
                    "Cannot delete a candidate associated with submitted ballots.");
        }
        candidates.delete(c);
        audit.logAdmin(actor, "CANDIDATE_DELETED", "CANDIDATE", String.valueOf(candidateId),
                "Deleted candidate \"" + c.getName() + "\" from election #" + c.getElectionId() + ".");
    }

    @Transactional
    public Candidate assignSymbol(AdminUser actor, Long candidateId, Long symbolId) {
        Candidate c = candidates.findById(candidateId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Candidate not found."));
        Election election = electionService.getRequired(c.getElectionId());
        if (electionService.isLockedForConfigChanges(election)) {
            throw new AdminException(HttpStatus.CONFLICT, "SYMBOLS_LOCKED",
                    "Symbol allocations are locked once polling begins.");
        }
        Long previousSymbolId = c.getSymbolId();
        if (symbolId == null) {
            c.setSymbolId(null);
            Candidate saved = candidates.saveAndFlush(c);
            recordAllocation(c.getElectionId(), candidateId, previousSymbolId, "REVOKED", actor, "Revoked symbol allocation.");
            audit.logAdmin(actor, "SYMBOL_REVOKED", "CANDIDATE", String.valueOf(candidateId),
                    "Revoked symbol allocation for \"" + c.getName() + "\".");
            return saved;
        }
        Symbol sym = symbols.findById(symbolId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Symbol not found."));
        if (!"ACTIVE".equals(sym.getStatus())) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "SYMBOL_INACTIVE", "Cannot allocate an inactive symbol.");
        }
        Optional<Candidate> existing = candidates.findByElectionIdAndSymbolId(c.getElectionId(), symbolId);
        if (existing.isPresent() && !existing.get().getCandidateId().equals(candidateId)) {
            throw new AdminException(HttpStatus.CONFLICT, "SYMBOL_ALREADY_ALLOCATED",
                    "Symbol \"" + sym.getName() + "\" is already allocated to another candidate in this election.");
        }
        c.setSymbolId(symbolId);
        try {
            Candidate saved = candidates.saveAndFlush(c);
            String action = previousSymbolId == null ? "ASSIGNED" : "REASSIGNED";
            recordAllocation(c.getElectionId(), candidateId, symbolId, action, actor,
                    "Symbol " + sym.getName() + " " + action.toLowerCase(Locale.ROOT) + " to " + c.getName());
            audit.logAdmin(actor, "SYMBOL_" + action, "CANDIDATE", String.valueOf(candidateId),
                    action + " symbol \"" + sym.getName() + "\" to candidate \"" + c.getName() + "\".");
            return saved;
        } catch (DataIntegrityViolationException ex) {
            throw new AdminException(HttpStatus.CONFLICT, "SYMBOL_ALREADY_ALLOCATED",
                    "Duplicate symbol allocation prevented by database constraint.");
        }
    }

    public List<Map<String, Object>> listSymbolsForElection(Long electionId) {
        List<Symbol> all = symbols.findAllByOrderBySymbolIdAsc();
        Map<Long, Candidate> allocatedMap = new HashMap<>();
        if (electionId != null) {
            for (Candidate c : candidates.findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(electionId)) {
                if (c.getSymbolId() != null) allocatedMap.put(c.getSymbolId(), c);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Symbol s : all) {
            Candidate holder = allocatedMap.get(s.getSymbolId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbolId", s.getSymbolId());
            m.put("name", s.getName());
            m.put("code", s.getCode());
            m.put("iconSvg", s.getIconSvg());
            m.put("imagePath", s.getImagePath());
            m.put("custom", s.isCustom());
            m.put("status", s.getStatus());
            m.put("allocated", holder != null);
            m.put("allocatedCandidateId", holder != null ? holder.getCandidateId() : null);
            m.put("allocatedCandidateName", holder != null ? holder.getName() : null);
            out.add(m);
        }
        return out;
    }

    @Transactional
    public Symbol uploadCustomSymbol(AdminUser actor, String name, MultipartFile file) {
        if (name == null || name.isBlank() || name.length() > 64) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_SYMBOL_NAME", "Symbol name must be 1–64 characters.");
        }
        String cleanName = name.trim();
        if (symbols.findByNameIgnoreCase(cleanName).isPresent()) {
            throw new AdminException(HttpStatus.CONFLICT, "SYMBOL_EXISTS", "A symbol with that name already exists.");
        }
        String ext = validateImageFile(file, MAX_SYMBOL_BYTES);
        String code = ("CUSTOM_" + cleanName.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(Locale.ROOT));
        if (code.length() > 28) code = code.substring(0, 28);
        code = code + "_" + (System.currentTimeMillis() % 1000);

        Symbol sym = new Symbol();
        sym.setName(cleanName);
        sym.setCode(code);
        sym.setCustom(true);
        sym.setStatus("ACTIVE");
        Symbol saved = symbols.save(sym);

        String filename = "symbol-" + saved.getSymbolId() + "." + ext;
        saveUploadedFile("symbols", filename, file);
        saved.setImagePath("/api/public/symbols/" + saved.getSymbolId() + "/image");
        symbols.save(saved);
        audit.logAdmin(actor, "CUSTOM_SYMBOL_UPLOADED", "SYMBOL", String.valueOf(saved.getSymbolId()),
                "Uploaded custom symbol \"" + cleanName + "\".");
        return saved;
    }

    @Transactional
    public Candidate uploadCandidatePhoto(AdminUser actor, Long candidateId, MultipartFile file) {
        Candidate c = candidates.findById(candidateId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Candidate not found."));
        Election election = electionService.getRequired(c.getElectionId());
        if (electionService.isLockedForConfigChanges(election)) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_LOCKED", "Cannot modify candidate photo after polling opens.");
        }
        String ext = validateImageFile(file, MAX_PHOTO_BYTES);
        String filename = "candidate-" + candidateId + "." + ext;
        saveUploadedFile("candidates", filename, file);
        c.setPhotoUrl("/api/public/candidates/" + candidateId + "/photo?v=" + System.currentTimeMillis());
        Candidate saved = candidates.save(c);
        audit.logAdmin(actor, "CANDIDATE_PHOTO_UPDATED", "CANDIDATE", String.valueOf(candidateId),
                "Uploaded photo for candidate \"" + c.getName() + "\".");
        return saved;
    }

    public byte[] readUpload(String folder, String prefix, Long id) {
        try {
            Path dir = UPLOAD_ROOT.resolve(folder);
            if (!Files.exists(dir)) return null;
            for (String ext : List.of("png", "jpg", "webp")) {
                Path p = dir.resolve(prefix + "-" + id + "." + ext);
                if (Files.exists(p)) return Files.readAllBytes(p);
            }
            return null;
        } catch (IOException ex) {
            return null;
        }
    }

    public String detectMediaType(String folder, String prefix, Long id) {
        Path dir = UPLOAD_ROOT.resolve(folder);
        if (Files.exists(dir.resolve(prefix + "-" + id + ".png"))) return "image/png";
        if (Files.exists(dir.resolve(prefix + "-" + id + ".jpg"))) return "image/jpeg";
        if (Files.exists(dir.resolve(prefix + "-" + id + ".webp"))) return "image/webp";
        return "application/octet-stream";
    }

    public Map<String, Object> previewCsvImport(Long electionId, String csvText) {
        electionService.getRequired(electionId);
        List<String> lines = csvText == null ? List.of() : Arrays.asList(csvText.split("\\r?\\n"));
        List<Map<String, Object>> validRows = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        if (lines.isEmpty()) {
            return Map.of("validRows", validRows, "errors", List.of(Map.of("row", 0, "error", "CSV is empty.")));
        }

        String[] header = parseCsvLine(lines.get(0));
        if (header.length < 2 || !"name".equalsIgnoreCase(header[0].trim()) || !"party".equalsIgnoreCase(header[1].trim())) {
            return Map.of("validRows", validRows, "errors",
                    List.of(Map.of("row", 1, "error", "Header must start with: name,party[,description,symbolCode,displayOrder]")));
        }

        Set<String> existingNames = new HashSet<>();
        candidates.findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(electionId)
                .forEach(c -> existingNames.add(c.getName().toLowerCase(Locale.ROOT)));
        Set<String> seenInCsv = new HashSet<>();

        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            String[] cols = parseCsvLine(line);
            int rowNum = i + 1;
            String name = cols.length > 0 ? cols[0].trim() : "";
            String party = cols.length > 1 ? cols[1].trim() : "";
            String desc = cols.length > 2 ? cols[2].trim() : "";
            String symbolCode = cols.length > 3 ? cols[3].trim() : "";
            int order = cols.length > 4 && cols[4].trim().matches("\\d+") ? Integer.parseInt(cols[4].trim()) : i;

            if (name.length() < 2 || name.length() > 100) {
                errors.add(Map.of("row", rowNum, "error", "Invalid candidate name (2–100 chars)."));
                continue;
            }
            if (party.length() < 2 || party.length() > 100) {
                errors.add(Map.of("row", rowNum, "error", "Invalid party/affiliation (2–100 chars)."));
                continue;
            }
            String key = name.toLowerCase(Locale.ROOT);
            if (existingNames.contains(key) || !seenInCsv.add(key)) {
                errors.add(Map.of("row", rowNum, "error", "Duplicate candidate name: " + name));
                continue;
            }
            Long symbolId = null;
            if (!symbolCode.isEmpty()) {
                symbolId = symbols.findByCodeIgnoreCase(symbolCode).map(Symbol::getSymbolId).orElse(null);
                if (symbolId == null) {
                    errors.add(Map.of("row", rowNum, "error", "Unknown symbol code: " + symbolCode));
                    continue;
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("party", party);
            row.put("description", desc);
            row.put("symbolCode", symbolCode);
            row.put("symbolId", symbolId);
            row.put("displayOrder", order);
            validRows.add(row);
        }
        return Map.of("validRows", validRows, "errors", errors);
    }

    @Transactional
    public int confirmCsvImport(AdminUser actor, Long electionId, List<Map<String, Object>> rows) {
        Election election = electionService.getRequired(electionId);
        if (electionService.isLockedForConfigChanges(election)) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_LOCKED", "Cannot import candidates after polling opens.");
        }
        int count = 0;
        for (Map<String, Object> row : rows) {
            createCandidate(actor, electionId, row);
            count++;
        }
        audit.logAdmin(actor, "CANDIDATE_CSV_IMPORT", "ELECTION", String.valueOf(electionId),
                "Imported " + count + " candidates via CSV.");
        return count;
    }

    private void recordAllocation(Long electionId, Long candidateId, Long symbolId, String action, AdminUser actor, String notes) {
        SymbolAllocation a = new SymbolAllocation();
        a.setElectionId(electionId);
        a.setCandidateId(candidateId);
        a.setSymbolId(symbolId);
        a.setAction(action);
        a.setActorAdminId(actor.getAdminId());
        a.setActorUsername(actor.getUsername());
        a.setNotes(notes);
        allocations.save(a);
    }

    private String validateImageFile(MultipartFile file, long maxBytes) {
        if (file == null || file.isEmpty()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "EMPTY_FILE", "Please select an image file.");
        }
        if (file.getSize() > maxBytes) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "FILE_TOO_LARGE", "Image exceeds maximum allowed size.");
        }
        try {
            byte[] bytes = file.getBytes();
            if (bytes.length >= 8 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47) {
                return "png";
            }
            if (bytes.length >= 3 && bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8 && bytes[2] == (byte) 0xFF) {
                return "jpg";
            }
            if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                    && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
                return "webp";
            }
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE_FORMAT",
                    "Only PNG, JPEG, or WEBP image files are permitted.");
        } catch (IOException ex) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "UPLOAD_READ_ERROR", "Unable to read uploaded file.");
        }
    }

    private void saveUploadedFile(String folder, String filename, MultipartFile file) {
        try {
            Path dir = UPLOAD_ROOT.resolve(folder);
            Files.createDirectories(dir);
            Files.write(dir.resolve(filename), file.getBytes(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "UPLOAD_SAVE_ERROR", "Failed to store uploaded file.");
        }
    }

    private static String trimOrNull(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    private static String[] parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    sb.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == ',' && !inQuotes) {
                fields.add(sb.toString());
                sb.setLength(0);
            } else {
                sb.append(ch);
            }
        }
        fields.add(sb.toString());
        return fields.toArray(String[]::new);
    }
}
