// Writes tle_set.csv and tle_cases.csv, the shared SGP4 cases of the Swift, Kotlin and C# engines.
//
//   node testdata/tle/make_tle_cases.mjs <folder with galileo.txt gps-ops.txt glo-ops.txt beidou.txt>
//
// The four files are the CelesTrak groups of the same names (FORMAT=tle). The answers come from satellite.js, the
// library of the website (run `npm ci` in trisat_web first), not from the engines under test. The observers are made up.
import fs from 'fs';
import path from 'path';
import { fileURLToPath, pathToFileURL } from 'url';

const here = path.dirname(fileURLToPath(import.meta.url));
const lib = path.join(here, '../../trisat_web/node_modules/satellite.js');
const pkg = JSON.parse(fs.readFileSync(path.join(lib, 'package.json')));
const sat = await import(pathToFileURL(path.join(lib, pkg.exports?.['.']?.import?.default ?? pkg.exports?.['.']?.import ?? pkg.module ?? pkg.main)).href);

// European GNSS Service Centre, constellation information, 2026-12-22
const GALILEO = {
  '0101': 11, '0102': 12, '0103': 19, '0201': 18, '0202': 14, '0203': 26, '0204': 22, '0206': 30, '0207': 7, '0208': 8,
  '0209': 9, '0210': 1, '0211': 2, '0212': 3, '0213': 4, '0214': 5, '0215': 21, '0216': 25, '0217': 27, '0218': 31,
  '0219': 36, '0220': 13, '0221': 15, '0222': 33, '0223': 34, '0224': 10, '0225': 29, '0226': 23, '0227': 6, '0232': 16,
  '0233': 28, '0234': 32,
};
// GLONASS number to orbital slot; 720 and 733 are spares without a slot of their own
const GLONASS = {
  730: 1, 747: 2, 744: 3, 759: 4, 756: 5, 704: 6, 745: 7, 703: 8, 702: 9, 723: 10, 705: 11, 758: 12, 721: 13, 752: 14,
  757: 15, 761: 16, 751: 17, 754: 18, 707: 19, 708: 20, 755: 21, 706: 22, 760: 24,
};
const number = {
  GALILEO: n => GALILEO[n.match(/GSAT(\d{4})/)[1]],
  GPS: n => +n.match(/PRN (\d+)/)[1],
  GLONASS: n => GLONASS[n.match(/\((\d{3})K?\)/)[1]] ?? '',
  BEIDOU: n => +n.match(/\(C(\d+)\)/)[1],
};

const times = ['2026-11-08T03:17:41Z', '2026-12-22T12:00:00Z', '2027-01-20T21:43:19Z'].map(t => new Date(t));
const observers = [[30, 40, 500], [-35, -60, 0], [0, 110, 1200]];
const set = ['constellation,number,name,line1,line2'];
const cases = ['catalog_number,unix_ms,lat_deg,lon_deg,height_m,teme_x_km,teme_y_km,teme_z_km,azimuth_deg,elevation_deg'];
const rad = Math.PI / 180;

for (const [constellation, file] of [['GALILEO', 'galileo'], ['GPS', 'gps-ops'], ['GLONASS', 'glo-ops'], ['BEIDOU', 'beidou']]) {
  const lines = fs.readFileSync(path.join(process.argv[2], file + '.txt'), 'utf8').split(/\r?\n/).map(l => l.trimEnd()).filter(Boolean);
  for (let i = 0; i + 2 < lines.length; i += 3) {
    const [name, l1, l2] = lines.slice(i, i + 3);
    const n = number[constellation](name);
    if (n === undefined) throw new Error('No number for ' + name);
    set.push([constellation, n, name, l1, l2].join(','));
    times.forEach((t, k) => {
      const [lat, lon, h] = observers[k];
      const { position: r } = sat.propagate(sat.twoline2satrec(l1, l2), t);
      const look = sat.ecfToLookAngles({ latitude: lat * rad, longitude: lon * rad, height: h / 1000 }, sat.eciToEcf(r, sat.gstime(t)));
      cases.push([+l1.slice(2, 7), t.getTime(), lat, lon, h, r.x.toFixed(4), r.y.toFixed(4), r.z.toFixed(4),
        (look.azimuth / rad).toFixed(5), (look.elevation / rad).toFixed(5)].join(','));
    });
  }
}
fs.writeFileSync(path.join(here, 'tle_set.csv'), set.join('\n') + '\n');
fs.writeFileSync(path.join(here, 'tle_cases.csv'), cases.join('\n') + '\n');
console.log(`${set.length - 1} satellites, ${cases.length - 1} cases`);
