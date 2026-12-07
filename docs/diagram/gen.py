"""Architecture diagram for docs/: writes an Excalidraw file and an SVG of the same layout.

Usage: python3 gen.py <out.excalidraw> <out.svg>   (or run build.sh, which rebuilds everything)
Edit the boxes and arrows below, then re-run build.sh. Output is deterministic (fixed seed).
"""
import json, random, sys, html
random.seed(7)
OUT, SVG = sys.argv[1], sys.argv[2]
els, boxes = [], {}
def rid(): return "".join(random.choice("abcdefghijklmnopqrstuvwxyz0123456789") for _ in range(16))
def base(t, x, y, w, h, **kw):
    e = dict(id=rid(), type=t, x=x, y=y, width=w, height=h, angle=0, strokeColor="#1e1e1e",
             backgroundColor="transparent", fillStyle="solid", strokeWidth=2, strokeStyle="solid",
             roughness=1, opacity=100, groupIds=[], frameId=None, roundness=None, seed=random.randint(1, 2**31),
             version=1, versionNonce=random.randint(1, 2**31), isDeleted=False, boundElements=[], updated=1,
             link=None, locked=False)
    e.update(kw); return e
def tsize(text, fs):
    lines = text.split("\n"); return max(len(l) for l in lines) * fs * 0.55, len(lines) * fs * 1.25
def text(x, y, s, fs=16, align="left", container=None, color="#1e1e1e", w=None, h=None):
    tw, th = tsize(s, fs)
    e = base("text", x, y, w or tw, h or th, text=s, originalText=s, fontSize=fs, fontFamily=6,
             textAlign=align, verticalAlign="middle" if container else "top", containerId=container,
             lineHeight=1.25, autoResize=True, strokeColor=color)
    els.append(e); return e
def zone(x, y, w, h, label, color="#868e96", bg="transparent", fs=18, ldx=12):
    z = base("rectangle", x, y, w, h, strokeStyle="dashed", strokeColor=color, backgroundColor=bg,
             strokeWidth=1, roundness={"type": 3}, opacity=100)
    els.append(z); text(x + ldx, y + 8, label, fs, color=color); return z
def box(key, x, y, w, h, s, bg, fs=15):
    b = base("rectangle", x, y, w, h, backgroundColor=bg, roundness={"type": 3})
    els.append(b); tw, th = tsize(s, fs)
    t = text(x + (w - tw) / 2, y + (h - th) / 2, s, fs, "center", b["id"])
    b["boundElements"].append({"type": "text", "id": t["id"]}); boxes[key] = b; return b
def arrow(a, b, pts, label=None, dashed=False, color="#1e1e1e", fs=13, at=None):
    x0, y0 = pts[0]
    rel = [[px - x0, py - y0] for px, py in pts]
    xs, ys = [p[0] for p in rel], [p[1] for p in rel]
    e = base("arrow", x0, y0, max(xs) - min(xs), max(ys) - min(ys), points=rel, strokeColor=color,
             strokeStyle="dashed" if dashed else "solid", startArrowhead=None, endArrowhead="arrow",
             startBinding={"elementId": boxes[a]["id"], "focus": 0, "gap": 4} if a else None,
             endBinding={"elementId": boxes[b]["id"], "focus": 0, "gap": 4} if b else None,
             lastCommittedPoint=None, elbowed=False)
    els.append(e)
    for k in (a, b):
        if k: boxes[k]["boundElements"].append({"type": "arrow", "id": e["id"]})
    if label:
        # label at the middle of the longest segment
        segs = [(pts[i], pts[i + 1]) for i in range(len(pts) - 1)]
        (sx, sy), (ex, ey) = max(segs, key=lambda s: abs(s[1][0] - s[0][0]) + abs(s[1][1] - s[0][1]))
        tw, th = tsize(label, fs)
        cx, cy = at or ((sx + ex) / 2, (sy + ey) / 2)
        t = text(cx - tw / 2, cy - th / 2, label, fs, "center", e["id"], color=color)
        e["boundElements"].append({"type": "text", "id": t["id"]})
    return e

# palette (Excalidraw's own)
CLIENT, ENTRY, SERVICE, DOMAIN, ADAPTER, EXTERNAL, STORE = "#ffd8a8", "#a5d8ff", "#d0bfff", "#ffec99", "#b2f2bb", "#e9ecef", "#99e9f2"

text(40, 30, "myHealthInsure GraphRAG Engine — architecture (Java 17 · Spring Boot 4.2 · LangGraph4j 1.9)", 26)

# Clients & ingestion
zone(40, 100, 260, 1000, "Clients & ingestion")
box("ui", 60, 150, 220, 90, "React chat UI\nlocalhost:3000\nquestions | answers", CLIENT)
box("cli", 60, 340, 220, 100, "CLI (java -jar app.jar)\nseed-graph\ningest-handbook\ndraw-graph", CLIENT)
box("seeder", 60, 560, 220, 90, "OntologySeeder\nwipe + seed the graph\nfrom Ontology.java", ADAPTER)
box("pdf", 60, 780, 220, 60, "BenefitSummary.pdf\n(9 pages)", "#ffffff")
box("indexer", 60, 900, 220, 100, "HandbookIndexer\nPDF → 150-token chunks\n→ embeddings → Chroma", ADAPTER)

# Application
zone(340, 100, 920, 880, "Spring Boot application  :8000")
zone(360, 140, 880, 150, "entrypoint/", "#1971c2")
box("rest", 380, 185, 200, 85, "REST API\nPOST /api/v1/chat\nGET /health", ENTRY)
box("clirun", 600, 185, 200, 85, "CliRunner\ndraw-graph →\nmermaid.ink (opt.)", ENTRY)
box("wiring", 820, 185, 190, 85, "wiring/\ncomposition root\n(Spring beans)", ENTRY)
box("sec", 1030, 185, 190, 85, "Security\nRS256 JWT + CORS\nmember_id, plan_id", ENTRY)

zone(360, 320, 880, 300, "service/ · LangGraph4j flow", "#6741d9", ldx=600)
box("extract", 380, 380, 190, 70, "extract\nLLM → clinical terms", SERVICE)
box("exec", 620, 380, 210, 70, "execute_neo4j\nfixed COVERAGE_QUERY", SERVICE)
box("sg", 900, 370, 320, 80, "synthesize_graph\nLLM reply from graph records\n→ \"Graph Ontology Path\"", SERVICE)
box("vf", 620, 510, 210, 70, "vector_fallback\nChroma top-k chunks", SERVICE)
box("sv", 900, 500, 320, 80, "synthesize_vector\nLLM reply from handbook\n→ \"Vector Fallback Path\"", SERVICE)

zone(360, 650, 880, 130, "domain/ · ports", "#e8590c")
box("pgraph", 380, 695, 260, 65, "GraphStore\nfindCoverage(terms)", DOMAIN)
box("phb", 670, 695, 260, 65, "HandbookRetriever\nretrieve(query)", DOMAIN)
box("pllm", 960, 695, 260, 65, "CoverageLanguageModel\nextractTerms · answerFrom…", DOMAIN)

zone(360, 810, 880, 150, "adapter/", "#2f9e44")
box("agraph", 380, 850, 260, 90, "Neo4jGraphStore\n$terms as parameter\nread-only · 5 s · 0 retries", ADAPTER)
box("ahb", 670, 850, 260, 90, "VectorStoreHandbookRetriever\nChromaVectorStore\ntop-k 2", ADAPTER)
box("allm", 960, 850, 260, 90, "SpringAiCoverageLanguageModel\nChatClient (Spring AI 2.1)\nreply: effort low · verbosity low", ADAPTER, 14)

# External
zone(1320, 140, 300, 840, "External services")
box("jwks", 1340, 190, 260, 70, "JWKS issuer\n(dev: local :9100)", EXTERNAL)
box("openai", 1340, 850, 260, 90, "OpenAI API\ngpt-5-mini (chat)\ntext-embedding-3-small", EXTERNAL)

# Data stores
zone(360, 1010, 580, 140, "Data stores (Docker)", ldx=190)
box("neo4j", 380, 1045, 260, 90, "Neo4j 5.10\nbolt :7687\ncoverage graph", STORE)
box("chroma", 670, 1045, 260, 90, "Chroma 1.5.9\n:8001\nhandbook index", STORE)

# Legend
zone(1320, 1010, 300, 140, "Legend")
text(1340, 1045, "solid arrow  = call / data flow\ndashed arrow = depends on / implements\npink dashed  = graph rule doesn't apply\n                      → answer from handbook\nentrypoint → service → domain ← adapter", 13)

# Arrows
arrow("ui", "rest", [(284, 210), (376, 210)], "chat +\nBearer JWT", at=(330, 250))
arrow("rest", "extract", [(475, 274), (475, 376)], "question")
arrow("cli", "clirun", [(170, 336), (170, 302), (700, 302), (700, 274)], "same jar, CLI mode", at=(250, 318))
arrow("sec", "jwks", [(1224, 225), (1336, 225)], "keys")
arrow("extract", "exec", [(574, 415), (616, 415)])
arrow("exec", "sg", [(834, 410), (896, 410)], "rows")
arrow("exec", "vf", [(725, 454), (725, 506)], "no terms · 0 rows · down")
arrow("vf", "sv", [(834, 545), (896, 545)])
arrow("sg", "vf", [(910, 454), (910, 488), (850, 488), (850, 525), (834, 525)], "not applicable", dashed=True, color="#c2255c", at=(968, 474))
arrow("vf", "phb", [(760, 584), (760, 691)], "nodes call ports", dashed=True, color="#6741d9")
for a, p, x in (("agraph", "pgraph", 510), ("ahb", "phb", 800), ("allm", "pllm", 1090)):
    arrow(a, p, [(x, 846), (x, 764)], "implements" if a == "ahb" else None, dashed=True, color="#2f9e44")
arrow("allm", "openai", [(1224, 895), (1336, 895)], "HTTPS")
arrow("agraph", "neo4j", [(510, 944), (510, 1041)], "Bolt")
arrow("ahb", "chroma", [(800, 944), (800, 1041)], "HTTP")
arrow("cli", "seeder", [(170, 444), (170, 556)], "seed-graph")
arrow("seeder", "neo4j", [(284, 605), (320, 605), (320, 1090), (376, 1090)], dashed=False)
arrow("pdf", "indexer", [(170, 844), (170, 896)], "ingest-handbook")
arrow("indexer", "chroma", [(170, 1004), (170, 1180), (800, 1180), (800, 1139)], "75 chunks")

doc = {"type": "excalidraw", "version": 2, "source": "https://excalidraw.com", "elements": els,
       "appState": {"viewBackgroundColor": "#ffffff", "gridSize": 20}, "files": {}}
json.dump(doc, open(OUT, "w"), indent=1)

# SVG preview of the same layout
W, H = 1660, 1220
o = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" font-family="Helvetica"><rect width="100%" height="100%" fill="white"/>',
     '<defs><marker id="m" markerWidth="10" markerHeight="8" refX="9" refY="4" orient="auto"><path d="M0,0 L10,4 L0,8" fill="none" stroke="context-stroke"/></marker></defs>']
byid = {e["id"]: e for e in els}
for e in els:
    if e["type"] == "rectangle":
        dash = ' stroke-dasharray="6 4"' if e["strokeStyle"] == "dashed" else ""
        o.append(f'<rect x="{e["x"]}" y="{e["y"]}" width="{e["width"]}" height="{e["height"]}" rx="10" fill="{e["backgroundColor"] if e["backgroundColor"]!="transparent" else "none"}" stroke="{e["strokeColor"]}" stroke-width="{e["strokeWidth"]}"{dash}/>')
for e in els:
    if e["type"] == "arrow":
        pts = " ".join(f'{e["x"]+px},{e["y"]+py}' for px, py in e["points"])
        dash = ' stroke-dasharray="6 4"' if e["strokeStyle"] == "dashed" else ""
        o.append(f'<polyline points="{pts}" fill="none" stroke="{e["strokeColor"]}" stroke-width="2"{dash} marker-end="url(#m)"/>')
for e in els:
    if e["type"] == "text":
        lines = e["text"].split("\n"); fs = e["fontSize"]
        c = byid.get(e["containerId"]) if e["containerId"] else None
        if c and c["type"] == "arrow":
            o.append(f'<rect x="{e["x"]-3}" y="{e["y"]-2}" width="{e["width"]+6}" height="{e["height"]+4}" fill="white"/>')
        for i, l in enumerate(lines):
            if e["textAlign"] == "center":
                x = e["x"] + e["width"] / 2; anchor = "middle"
            else:
                x = e["x"]; anchor = "start"
            y = e["y"] + fs * 1.25 * i + fs
            o.append(f'<text x="{x}" y="{y}" font-size="{fs}" text-anchor="{anchor}" fill="{e["strokeColor"]}">{html.escape(l)}</text>')
o.append("</svg>")
open(SVG, "w").write("\n".join(o))
print(len(els), "elements")
