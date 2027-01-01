"""ICON-CH1 (1 km, run di controllo) -> file leggeri per l'app."""
import gzip, json, datetime as dt, pathlib
import numpy as np, requests, eccodes
from scipy.spatial import cKDTree
from meteodatalab import ogd_api

# La tua zona di volo: modifica qui
LAT0, LAT1, LON0, LON1, STEP = 45.5, 46.5, 8.5, 10.5, 0.01
ALT = [1000, 1500, 2000, 2500, 3000, 3500]   # metri slm
HOURS = 12
COLL = "ogd-forecasting-icon-ch1"
OUT = pathlib.Path("out"); OUT.mkdir(exist_ok=True)

def get(var, ref, lead):
    req = ogd_api.Request(collection=COLL, variable=var, ref_time=ref,
                          perturbed=False, lead_time=dt.timedelta(hours=lead))
    return ogd_api.get_from_ogd(req).squeeze()

def heights():
    url = f"https://data.geo.admin.ch/api/stac/v1/collections/ch.meteoschweiz.{COLL}/assets"
    assets = requests.get(url, timeout=60).json()["assets"]
    href = next(a["href"] for a in assets if a["id"].startswith("vertical_constants"))
    pathlib.Path("hhl.grib2").write_bytes(requests.get(href, timeout=600).content)
    levels = {}
    with open("hhl.grib2", "rb") as f:
        while (g := eccodes.codes_grib_new_from_file(f)) is not None:
            if eccodes.codes_get(g, "shortName").upper() in ("HHL", "H"):
                levels[eccodes.codes_get(g, "level")] = eccodes.codes_get_values(g)
            eccodes.codes_release(g)
    half = np.stack([levels[k] for k in sorted(levels)])   # dall'alto al basso
    return (half[:-1] + half[1:]) / 2

# primo download: fissa la corsa, cosi' non se ne mischiano due
first = get("U", "latest", 0)
ref = first.ref_time.values.astype("datetime64[s]").item().replace(tzinfo=dt.timezone.utc)
lon, lat = first.lon.values, first.lat.values

# griglia regolare -> triangolo piu' vicino
glat = np.arange(LAT0, LAT1 + 1e-9, STEP)
glon = np.arange(LON0, LON1 + 1e-9, STEP)
k = np.cos(np.radians(LAT0))
mlon, mlat = np.meshgrid(glon, glat)
_, idx = cKDTree(np.c_[lon * k, lat]).query(np.c_[mlon.ravel() * k, mlat.ravel()])

z = heights()[:, idx]          # (livelli, punti)
z_up = z[::-1]                 # dal basso all'alto
cols = np.arange(idx.size)

def at_altitude(field, alt):
    v = field[:, idx][::-1]
    above = (z_up < alt).sum(axis=0).clip(1, len(z_up) - 1)
    z1, z2 = z_up[above - 1, cols], z_up[above, cols]
    w = (alt - z1) / (z2 - z1)
    r = v[above - 1, cols] * (1 - w) + v[above, cols] * w
    r[z_up[0] > alt] = np.nan   # quota sotto il terreno
    return r

def pack(a):
    return [None if np.isnan(x) else int(round(float(x) * 3.6)) for x in a]

now = dt.datetime.now(dt.timezone.utc)
start = max(0, int((now - ref).total_seconds() // 3600))
times = []
for lead in range(start, min(start + HOURS, 34)):
    u = get("U", ref, lead).transpose("z", "cell").values
    v = get("V", ref, lead).transpose("z", "cell").values
    data = {str(a): {"u": pack(at_altitude(u, a)), "v": pack(at_altitude(v, a))} for a in ALT}
    stamp = (ref + dt.timedelta(hours=lead)).strftime("%Y%m%d%H")
    with gzip.open(OUT / f"{stamp}.json.gz", "wt") as f:
        json.dump(data, f, separators=(",", ":"))
    times.append(stamp)
    print("ok", stamp)

(OUT / "index.json").write_text(json.dumps({
    "run": ref.isoformat(), "times": times, "alt": ALT, "unit": "km/h",
    "lat0": LAT0, "lon0": LON0, "step": STEP, "ny": len(glat), "nx": len(glon)}))
