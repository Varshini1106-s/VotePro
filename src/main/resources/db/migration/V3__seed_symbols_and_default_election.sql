-- VotePro V3: Seed 25 generic vector election symbols, default demo election, and default settings

INSERT IGNORE INTO symbols (name, code, icon_svg, is_custom, status) VALUES
('Lotus', 'LOTUS', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3c2 3 3 6 3 9s-1 5-3 7c-2-2-3-4-3-7s1-6 3-9z"/><path d="M12 19c-4 0-7-2.5-8-6 2.5-.5 5 .5 6.5 2.5"/><path d="M12 19c4 0 7-2.5 8-6-2.5-.5-5 .5-6.5 2.5"/></svg>', 0, 'ACTIVE'),
('Tree', 'TREE', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3l-5 7h3l-4 6h12l-4-6h3l-5-7z"/><path d="M12 16v5"/><path d="M9 21h6"/></svg>', 0, 'ACTIVE'),
('Sun', 'SUN', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41"/></svg>', 0, 'ACTIVE'),
('Moon', 'MOON', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M21 12.79A9 9 0 1 1 11.21 3a7 7 0 0 0 9.79 9.79z"/></svg>', 0, 'ACTIVE'),
('Star', 'STAR', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"/></svg>', 0, 'ACTIVE'),
('Book', 'BOOK', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"/><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"/></svg>', 0, 'ACTIVE'),
('Pen', 'PEN', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20h9"/><path d="M16.5 3.5a2.12 2.12 0 0 1 3 3L7 19l-4 1 1-4 12.5-12.5z"/></svg>', 0, 'ACTIVE'),
('Lamp', 'LAMP', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18h6M10 22h4"/><path d="M15.09 14c.18-.98.65-1.74 1.41-2.5A4.65 4.65 0 0 0 18 8 6 6 0 0 0 6 8c0 1 .23 2.23 1.5 3.5A4.61 4.61 0 0 1 8.91 14"/></svg>', 0, 'ACTIVE'),
('Bell', 'BELL', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9"/><path d="M13.73 21a2 2 0 0 1-3.46 0"/></svg>', 0, 'ACTIVE'),
('Key', 'KEY', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="7.5" cy="15.5" r="4.5"/><path d="M21 2l-9.6 9.6"/><path d="M15.5 7.5l3 3L22 7l-3-3"/></svg>', 0, 'ACTIVE'),
('Bicycle', 'BICYCLE', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="5.5" cy="17.5" r="3.5"/><circle cx="18.5" cy="17.5" r="3.5"/><path d="M15 6a1 1 0 1 0 0-2 1 1 0 0 0 0 2zm-3 11.5V14l-3-3 4-3 2 3h3"/></svg>', 0, 'ACTIVE'),
('Umbrella', 'UMBRELLA', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M23 12a11.05 11.05 0 0 0-22 0zm-5 7a3 3 0 0 1-6 0v-7"/></svg>', 0, 'ACTIVE'),
('Clock', 'CLOCK', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="9"/><polyline points="12 7 12 12 15 14"/></svg>', 0, 'ACTIVE'),
('Leaf', 'LEAF', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M11 20A7 7 0 0 1 9.8 6.1C15.5 5 17 4.48 19 2c1 2 2 4.18 2 8 0 5.5-4.78 10-10 10z"/><path d="M2 21c0-3 1.85-5.36 5.08-6C9.5 14.52 12 13 13 12"/></svg>', 0, 'ACTIVE'),
('Apple', 'APPLE', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 6c-3-1-6 1-6 5 0 4.5 2.5 9 6 9s6-4.5 6-9c0-4-3-6-6-5z"/><path d="M12 6c0-2 1.5-3.5 3-4"/></svg>', 0, 'ACTIVE'),
('Flag', 'FLAG', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 15s1-1 4-1 5 2 8 2 4-1 4-1V3s-1 1-4 1-5-2-8-2-4 1-4 1z"/><line x1="4" y1="22" x2="4" y2="15"/></svg>', 0, 'ACTIVE'),
('Shield', 'SHIELD', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/></svg>', 0, 'ACTIVE'),
('Anchor', 'ANCHOR', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="5" r="3"/><line x1="12" y1="22" x2="12" y2="8"/><path d="M5 12H2a10 10 0 0 0 20 0h-3"/></svg>', 0, 'ACTIVE'),
('Crown', 'CROWN', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M2 18h20l-2-11-5 4-3-6-3 6-5-4-2 11z"/><path d="M4 21h16"/></svg>', 0, 'ACTIVE'),
('Mountain', 'MOUNTAIN', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="m8 3 4 8 5-5 5 15H2L8 3z"/></svg>', 0, 'ACTIVE'),
('House', 'HOUSE', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 9l9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/><polyline points="9 22 9 12 15 12 15 22"/></svg>', 0, 'ACTIVE'),
('Rocket', 'ROCKET', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4.5 16.5c-1.5 1.26-2 5-2 5s3.74-.5 5-2c.71-.84.7-2.13-.09-2.91a2.18 2.18 0 0 0-2.91-.09z"/><path d="M12 15l-3-3a22 22 0 0 1 2-3.95A12.88 12.88 0 0 1 22 2c0 2.72-.78 7.5-6 11a22.35 22.35 0 0 1-4 2z"/></svg>', 0, 'ACTIVE'),
('Globe', 'GLOBE', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="9"/><line x1="2" y1="12" x2="22" y2="12"/><path d="M12 3a14 14 0 0 1 0 18 14 14 0 0 1 0-18z"/></svg>', 0, 'ACTIVE'),
('Diamond', 'DIAMOND', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M6 3h12l4 6-10 12L2 9l4-6z"/><path d="M2 9h20"/></svg>', 0, 'ACTIVE'),
('Butterfly', 'BUTTERFLY', '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 5v14"/><path d="M12 9c-3-4-8-4-8 0 0 2.5 2 4 4 4-2 1-3 3-2 5 2 2 5 0 6-3"/><path d="M12 9c3-4 8-4 8 0 0 2.5-2 4-4 4 2 1 3 3 2 5-2 2-5 0-6-3"/></svg>', 0, 'ACTIVE');

-- Default VotePro demo election (id = 1)
INSERT IGNORE INTO elections (election_id, title, description, status, min_age, require_eligible_status, allow_nota, tie_rule)
VALUES (1, 'VotePro Demo Election', 'Single-election educational voting simulation.', 'OPEN', 18, 1, 1, 'NO_WINNER');

-- Seed default 3 candidates for election 1 if none exist
INSERT INTO candidates (election_id, name, party, description, symbol_id, display_order, active)
SELECT 1, 'Candidate A', 'United Progress Party', 'Demo candidate focusing on civic modernization.',
       (SELECT symbol_id FROM symbols WHERE code = 'SUN'), 1, 1
WHERE NOT EXISTS (SELECT 1 FROM candidates WHERE election_id = 1 AND name = 'Candidate A');

INSERT INTO candidates (election_id, name, party, description, symbol_id, display_order, active)
SELECT 1, 'Candidate B', 'Green Alliance', 'Demo candidate focusing on sustainability and parks.',
       (SELECT symbol_id FROM symbols WHERE code = 'TREE'), 2, 1
WHERE NOT EXISTS (SELECT 1 FROM candidates WHERE election_id = 1 AND name = 'Candidate B');

INSERT INTO candidates (election_id, name, party, description, symbol_id, display_order, active)
SELECT 1, 'Candidate C', 'National Forward', 'Demo candidate focusing on infrastructure and education.',
       (SELECT symbol_id FROM symbols WHERE code = 'STAR'), 3, 1
WHERE NOT EXISTS (SELECT 1 FROM candidates WHERE election_id = 1 AND name = 'Candidate C');

-- Backfill candidate_id on legacy election 1 ballots without altering candidate names or fabricating votes
UPDATE ballots b
JOIN candidates c ON c.election_id = 1 AND c.name = b.candidate
SET b.candidate_id = c.candidate_id
WHERE b.election_id = 1 AND b.candidate_id IS NULL AND b.candidate <> 'NOTA';

-- Backfill voter_participations for any existing voters who have already voted in election 1
INSERT IGNORE INTO voter_participations (election_id, user_id)
SELECT 1, user_id FROM users WHERE has_voted = 1;

-- Default system settings
INSERT IGNORE INTO system_settings (setting_key, setting_value, updated_by) VALUES
('portal.title', 'VotePro Institutional Election Platform', 'system'),
('results.default_chart', 'horizontal_bar', 'system'),
('results.default_sort', 'votes_desc', 'system'),
('security.max_failed_attempts', '5', 'system'),
('security.lockout_minutes', '15', 'system');
