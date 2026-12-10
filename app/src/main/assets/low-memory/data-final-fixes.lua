-- Factorio keeps every sound file in memory as it is on disk, and the base game's music is 98 MB of its 157: three
-- songs, two interludes and the menu's stay.
local KEPT_TRACKS = {
  ["after-the-crash"] = true, ["resource-deficiency"] = true, ["automation"] = true,
  ["anomaly"] = true, ["transmit"] = true,
}
local VARIATIONS = 2

for name, track in pairs(data.raw["ambient-sound"] or {}) do
  if track.track_type ~= "menu-track" and not KEPT_TRACKS[name] then data.raw["ambient-sound"][name] = nil end
end

local function is_sound(v)
  return type(v) == "table" and type(v.filename) == "string" and (v.filename:sub(-4) == ".ogg" or v.filename:sub(-4) == ".wav")
end

-- 2.0 writes most variations as a bare list of files, not under "variations".
local seen = {}
local function trim(t)
  if seen[t] then return end
  seen[t] = true
  if #t > VARIATIONS and is_sound(t[1]) then
    for i = #t, VARIATIONS + 1, -1 do t[i] = nil end
  end
  for _, child in pairs(t) do
    if type(child) == "table" then trim(child) end
  end
end
for _, prototypes in pairs(data.raw) do trim(prototypes) end
