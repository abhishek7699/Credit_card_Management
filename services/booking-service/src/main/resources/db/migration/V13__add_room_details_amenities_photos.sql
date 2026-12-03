-- Guest front office: richer room details, amenities and photos (all served to the guest by the
-- availability search). Photos are illustrations bundled with the frontend (public/rooms/), so
-- the url is a path on the app's own host, never a hotlink.
ALTER TABLE rooms ADD COLUMN description  VARCHAR(500) NOT NULL DEFAULT '';
ALTER TABLE rooms ADD COLUMN bed_type     VARCHAR(40)  NOT NULL DEFAULT 'Queen bed';
ALTER TABLE rooms ADD COLUMN size_sqm     INT4         NOT NULL DEFAULT 24;
ALTER TABLE rooms ADD COLUMN max_guests   INT4         NOT NULL DEFAULT 2;
ALTER TABLE rooms ADD COLUMN room_view    VARCHAR(20)  NOT NULL DEFAULT 'CITY';
ALTER TABLE rooms ADD COLUMN bathroom     VARCHAR(20)  NOT NULL DEFAULT 'PRIVATE_SHOWER';

CREATE TABLE room_amenities (
    room_id UUID        NOT NULL REFERENCES rooms (id),
    amenity VARCHAR(30) NOT NULL,
    PRIMARY KEY (room_id, amenity)
);

CREATE TABLE room_photos (
    room_id  UUID         NOT NULL REFERENCES rooms (id),
    position INT4         NOT NULL,
    url      VARCHAR(200) NOT NULL,
    alt      VARCHAR(200) NOT NULL,
    PRIMARY KEY (room_id, position)
);

UPDATE rooms SET room_view = 'GARDEN', bed_type = 'Queen bed', size_sqm = 24, max_guests = 2, bathroom = 'PRIVATE_SHOWER', nightly_rate = 119.00 WHERE room_number = '101';
UPDATE rooms SET room_view = 'GARDEN', bed_type = 'Queen bed', size_sqm = 24, max_guests = 2, bathroom = 'PRIVATE_SHOWER', nightly_rate = 119.00 WHERE room_number = '102';
UPDATE rooms SET room_view = 'GARDEN', bed_type = 'Twin beds', size_sqm = 26, max_guests = 2, bathroom = 'PRIVATE_SHOWER', nightly_rate = 125.00 WHERE room_number = '103';
UPDATE rooms SET room_view = 'CITY', bed_type = 'Queen bed', size_sqm = 24, max_guests = 2, bathroom = 'PRIVATE_SHOWER', nightly_rate = 129.00 WHERE room_number = '104';
UPDATE rooms SET room_view = 'CITY', bed_type = 'Twin beds', size_sqm = 26, max_guests = 2, bathroom = 'PRIVATE_SHOWER', nightly_rate = 129.00 WHERE room_number = '105';
UPDATE rooms SET room_view = 'CITY', bed_type = 'Queen bed and sofa bed', size_sqm = 28, max_guests = 3, bathroom = 'PRIVATE_SHOWER', nightly_rate = 139.00 WHERE room_number = '106';
UPDATE rooms SET room_view = 'GARDEN', bed_type = 'King bed', size_sqm = 32, max_guests = 2, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 169.00 WHERE room_number = '201';
UPDATE rooms SET room_view = 'GARDEN', bed_type = 'King bed', size_sqm = 32, max_guests = 2, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 169.00 WHERE room_number = '202';
UPDATE rooms SET room_view = 'CITY', bed_type = 'King bed', size_sqm = 34, max_guests = 3, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 189.00 WHERE room_number = '203';
UPDATE rooms SET room_view = 'CITY', bed_type = 'Two double beds', size_sqm = 36, max_guests = 4, bathroom = 'PRIVATE_SHOWER', nightly_rate = 199.00 WHERE room_number = '204';
UPDATE rooms SET room_view = 'SUNNY', bed_type = 'King bed', size_sqm = 36, max_guests = 3, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 209.00 WHERE room_number = '205';
UPDATE rooms SET room_view = 'SUNNY', bed_type = 'Two double beds', size_sqm = 40, max_guests = 4, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 219.00 WHERE room_number = '206';
UPDATE rooms SET room_view = 'CITY', bed_type = 'King bed and sofa bed', size_sqm = 52, max_guests = 4, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 259.00 WHERE room_number = '301';
UPDATE rooms SET room_view = 'CITY', bed_type = 'King bed and sofa bed', size_sqm = 52, max_guests = 4, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 269.00 WHERE room_number = '302';
UPDATE rooms SET room_view = 'GARDEN', bed_type = 'King bed and sofa bed', size_sqm = 55, max_guests = 4, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 279.00 WHERE room_number = '303';
UPDATE rooms SET room_view = 'SUNNY', bed_type = 'King bed and sofa bed', size_sqm = 58, max_guests = 4, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 299.00 WHERE room_number = '304';
UPDATE rooms SET room_view = 'SUNNY', bed_type = 'King bed and sofa bed', size_sqm = 58, max_guests = 4, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 309.00 WHERE room_number = '305';
UPDATE rooms SET room_view = 'SUNNY', bed_type = 'King bed and sofa bed', size_sqm = 64, max_guests = 5, bathroom = 'PRIVATE_BATHTUB', nightly_rate = 349.00 WHERE room_number = '306';

-- Descriptions: one sentence for the room type plus one for the view.
UPDATE rooms SET description =
    CASE room_type
        WHEN 'STANDARD' THEN 'A calm, well-lit room with everything you need for a short stay.'
        WHEN 'DELUXE'   THEN 'A spacious room with a comfortable work area and room to unwind.'
        ELSE                 'A generous suite with a separate seating area, made for longer stays.'
    END || ' ' ||
    CASE room_view
        WHEN 'GARDEN' THEN 'Its windows look out over the quiet garden.'
        WHEN 'SUNNY'  THEN 'It faces the sun for most of the day.'
        ELSE               'It looks out over the city skyline.'
    END;

INSERT INTO room_amenities (room_id, amenity) SELECT id, 'WIFI' FROM rooms WHERE room_number IN ('101', '102', '103', '104', '105', '106', '201', '202', '203', '204', '205', '206', '301', '302', '303', '304', '305', '306');
INSERT INTO room_amenities (room_id, amenity) SELECT id, 'TV' FROM rooms WHERE room_number IN ('101', '102', '103', '104', '105', '106', '201', '202', '203', '204', '205', '206', '301', '302', '303', '304', '305', '306');
INSERT INTO room_amenities (room_id, amenity) SELECT id, 'MINIBAR' FROM rooms WHERE room_number IN ('201', '202', '203', '204', '205', '206', '301', '302', '303', '304', '305', '306');
INSERT INTO room_amenities (room_id, amenity) SELECT id, 'AIR_CONDITIONING' FROM rooms WHERE room_number IN ('101', '102', '103', '104', '105', '106', '201', '202', '203', '204', '205', '206', '301', '302', '303', '304', '305', '306');
INSERT INTO room_amenities (room_id, amenity) SELECT id, 'DESK' FROM rooms WHERE room_number IN ('104', '105', '106', '201', '202', '203', '204', '205', '206', '301', '302', '303', '304', '305', '306');

-- Three photos per room: the room, its bathroom, and the view.
INSERT INTO room_photos (room_id, position, url, alt)
SELECT id, 0,
       '/rooms/room-' || lower(room_type) || '-' || lower(room_view) || '-' ||
           CASE WHEN bed_type IN ('Twin beds', 'Two double beds') THEN 'twin' ELSE 'single' END || '.svg',
       'Room ' || room_number || ', ' || lower(bed_type)
FROM rooms;
INSERT INTO room_photos (room_id, position, url, alt)
SELECT id, 1,
       CASE bathroom WHEN 'PRIVATE_BATHTUB' THEN '/rooms/bathroom-bathtub.svg' ELSE '/rooms/bathroom-shower.svg' END,
       'Private bathroom of room ' || room_number
FROM rooms;
INSERT INTO room_photos (room_id, position, url, alt)
SELECT id, 2, '/rooms/view-' || lower(room_view) || '.svg',
       'The ' || lower(room_view) || ' view from room ' || room_number
FROM rooms;
