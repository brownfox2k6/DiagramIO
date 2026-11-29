#!/usr/bin/env python3
"""
Deterministic realistic dataset generator for DiagramIO Phase 2 load testing (S1-S4).

Generates reproducible users, UML/ERD diagrams with realistic 100 KB - 1.5 MB JSONB
payloads (within the 2 MB DiagramData limit), immutable diagram_versions snapshots,
and view/edit diagram_shares tokens, then self-verifies row counts and JSON schema.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import random
import sys
import time
import uuid
from pathlib import Path
from typing import Any

import psycopg2
from psycopg2.extras import execute_values

MAX_DIAGRAM_BYTES = 2 * 1024 * 1024  # 2 MB invariant from DiagramData.MAX_BYTES

# Matches V2__seed_sample_user.sql ("uet123456" hashed with BCrypt cost 10)
DEFAULT_PASSWORD_PLAIN = "uet123456"
DEFAULT_PASSWORD_HASH = "$2a$10$jqmc./tQysLyXTNGg8M4CeIlAO5GffLskOQWPRLjPYfLidU3fVWEO"

VIETNAMESE_TITLES = [
    "Kiến trúc hệ thống thanh toán trực tuyến",
    "Sơ đồ cơ sở dữ liệu quản lý đơn hàng",
    "Thiết kế xác thực người dùng và phiên đăng nhập",
    "Luồng xử lý giỏ hàng và mã khuyến mãi",
    "Mô hình phân quyền doanh nghiệp đa chi nhánh",
    "Quản lý tồn kho và điều phối vận chuyển",
    "Hệ thống thông báo thời gian thực",
    "Lưu trữ lịch sử phiên bản tài liệu kỹ thuật",
    "Cổng tích hợp đối tác ngân hàng",
    "Phân tích dữ liệu hành vi khách hàng",
]

ASCII_TITLES = [
    "Order Fulfillment Architecture",
    "Payment Gateway ERD Schema",
    "Auth Token Lifecycle UML",
    "Inventory Service Domain Model",
    "Analytics Pipeline Components",
    "Billing Ledger State Machine",
    "Notification Dispatch Workflow",
    "Catalog Search Index Topology",
    "Customer Identity Data Model",
    "Audit Trail Storage Architecture",
]

SEARCH_KEYWORDS = [
    "Kiến trúc",
    "thanh toán",
    "đơn hàng",
    "xác thực",
    "phân quyền",
    "Order",
    "Payment",
    "Auth",
    "Inventory",
    "Schema",
]

PROFILES = {
    "smoke": {
        "users": 10,
        "diagrams": 40,
        "versions_per_diagram": 3,
        "hot_diagrams": 8,
        "min_kb": 100,
        "max_kb": 1200,
    },
    "medium": {
        "users": 30,
        "diagrams": 400,
        "versions_per_diagram": 3,
        "hot_diagrams": 20,
        "min_kb": 100,
        "max_kb": 1500,
    },
    "full": {
        "users": 100,
        "diagrams": 2000,
        "versions_per_diagram": 3,
        "hot_diagrams": 30,
        "min_kb": 100,
        "max_kb": 1500,
    },
}


def det_uuid(rng: random.Random) -> str:
    return str(uuid.UUID(int=rng.getrandbits(128), version=4))


def det_share_token(rng: random.Random, diagram_id: str, role: str, idx: int) -> str:
    material = f"{diagram_id}:{role}:{idx}:{rng.getrandbits(128)}".encode("utf-8")
    return hashlib.sha256(material).hexdigest()[:48]


def _make_uml_node(idx: int) -> dict[str, Any]:
    return {
        "id": f"uml-node-{idx:04d}",
        "type": "umlClass",
        "position": {"x": (idx % 20) * 260, "y": (idx // 20) * 220},
        "data": {
            "name": f"ServiceComponent{idx:04d}",
            "stereotype": "<<service>>" if idx % 3 == 0 else "<<entity>>",
            "package": f"com.diagramio.module{idx % 12}",
            "attributes": [
                {"visibility": "-", "name": "id", "type": "UUID"},
                {"visibility": "-", "name": "status", "type": "WorkflowState"},
                {"visibility": "-", "name": "updatedAt", "type": "Instant"},
                {"visibility": "-", "name": "description", "type": "String"},
            ],
            "methods": [
                {"visibility": "+", "name": f"executeAction{idx % 7}", "params": ["Command cmd"], "returns": "Result"},
                {"visibility": "+", "name": "validateInvariant", "params": ["Context ctx"], "returns": "boolean"},
                {"visibility": "#", "name": "auditChange", "params": ["UUID actorId", "String note"], "returns": "void"},
            ],
            "notes": f"Mô tả thành phần nghiệp vụ #{idx} cho sơ đồ UML Phase 2.",
        },
    }


def _make_erd_node(idx: int) -> dict[str, Any]:
    return {
        "id": f"erd-table-{idx:04d}",
        "type": "erdTable",
        "position": {"x": (idx % 18) * 280, "y": (idx // 18) * 240},
        "data": {
            "tableName": f"tbl_domain_entity_{idx:04d}",
            "schema": "public",
            "columns": [
                {"name": "id", "type": "UUID", "pk": True, "nullable": False},
                {"name": "tenant_id", "type": "UUID", "pk": False, "nullable": False},
                {"name": "code", "type": "VARCHAR(64)", "unique": True, "nullable": False},
                {"name": "display_name", "type": "VARCHAR(255)", "nullable": False},
                {"name": "payload_meta", "type": "JSONB", "nullable": True},
                {"name": "version", "type": "INT", "default": "1", "nullable": False},
                {"name": "created_at", "type": "TIMESTAMPTZ", "nullable": False},
                {"name": "updated_at", "type": "TIMESTAMPTZ", "nullable": False},
            ],
            "indexes": [
                {"name": f"idx_entity_{idx:04d}_tenant_updated", "columns": ["tenant_id", "updated_at"]},
            ],
            "comment": f"Bảng thực thể #{idx} lưu trữ thông tin nghiệp vụ chuẩn UTF-8.",
        },
    }


def _make_edge(idx: int, source_id: str, target_id: str, diagram_type: str) -> dict[str, Any]:
    if diagram_type == "UML":
        rel = ["association", "dependency", "composition", "implements"][idx % 4]
        return {
            "id": f"uml-edge-{idx:04d}",
            "source": source_id,
            "target": target_id,
            "relation": rel,
            "label": f"{rel}_{idx}",
            "multiplicity": {"source": "1", "target": "0..*"},
        }
    return {
        "id": f"erd-edge-{idx:04d}",
        "source": source_id,
        "target": target_id,
        "sourceColumn": "id",
        "targetColumn": "tenant_id",
        "cardinality": "1:N" if idx % 2 == 0 else "1:1",
        "onDelete": "CASCADE",
    }


class PayloadTemplatePool:
    """
    Pre-builds deterministic UML and ERD JSON templates at target byte buckets
    (100 KB - 1.5 MB) so generating thousands of realistic diagrams stays fast while
    every diagram still gets unique root node metadata.
    """

    def __init__(self, min_kb: int, max_kb: int) -> None:
        buckets = sorted(
            {
                min_kb,
                min(max_kb, max(min_kb, 150)),
                min(max_kb, max(min_kb, 300)),
                min(max_kb, max(min_kb, 600)),
                min(max_kb, max(min_kb, 1000)),
                max_kb,
            }
        )
        self.buckets = buckets
        self._templates: dict[tuple[str, int], tuple[str, str]] = {}
        for dtype in ("UML", "ERD"):
            for kb in buckets:
                self._templates[(dtype, kb)] = self._build_template(dtype, kb * 1024)

    @staticmethod
    def _build_template(diagram_type: str, target_bytes: int) -> tuple[str, str]:
        safe_target = min(target_bytes, MAX_DIAGRAM_BYTES - 4096)
        nodes: list[dict[str, Any]] = []
        edges: list[dict[str, Any]] = []
        idx = 1

        # Build nodes + edges until serialized UTF-8 byte length approaches target
        estimated = 32
        while estimated < safe_target:
            node = _make_uml_node(idx) if diagram_type == "UML" else _make_erd_node(idx)
            node_bytes = len(json.dumps(node, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
            if estimated + node_bytes > safe_target and nodes:
                break
            nodes.append(node)
            estimated += node_bytes + 1
            if idx > 1:
                prev_id = nodes[idx - 2]["id"]
                edge = _make_edge(idx - 1, prev_id, node["id"], diagram_type)
                edge_bytes = len(json.dumps(edge, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
                if estimated + edge_bytes <= safe_target:
                    edges.append(edge)
                    estimated += edge_bytes + 1
            idx += 1

        # Split JSON into prefix and suffix around the first node so we can inject
        # a unique per-diagram marker node without re-serializing the entire payload.
        nodes_tail = json.dumps(nodes, ensure_ascii=False, separators=(",", ":"))[1:]  # strip leading '['
        edges_json = json.dumps(edges, ensure_ascii=False, separators=(",", ":"))
        suffix = f",{nodes_tail},\"edges\":{edges_json}}}"
        return ('{"nodes":[', suffix)

    def render(self, diagram_type: str, bucket_kb: int, marker_id: str, label: str) -> str:
        prefix, suffix = self._templates[(diagram_type, bucket_kb)]
        marker_node = json.dumps(
            {
                "id": marker_id,
                "type": "rootMeta",
                "position": {"x": 0, "y": 0},
                "data": {"label": label, "diagramType": diagram_type, "bucketKb": bucket_kb},
            },
            ensure_ascii=False,
            separators=(",", ":"),
        )
        payload = f"{prefix}{marker_node}{suffix}"
        if len(payload.encode("utf-8")) > MAX_DIAGRAM_BYTES:
            raise ValueError(f"Generated payload exceeds 2 MB limit for {marker_id}")
        return payload


def choose_bucket_kb(rng: random.Random, buckets: list[int]) -> int:
    # Weighted realistic distribution: mostly 100-600 KB, ~20% large 1.0-1.5 MB
    roll = rng.random()
    if len(buckets) == 1:
        return buckets[0]
    if roll < 0.40:
        return buckets[min(1, len(buckets) - 1)]
    if roll < 0.80:
        return buckets[min(len(buckets) // 2, len(buckets) - 1)]
    return buckets[-1]


def verify_seeded_data(conn: Any, rng: random.Random, sample_size: int = 25) -> dict[str, Any]:
    with conn.cursor() as cur:
        counts = {}
        for table in ("users", "diagrams", "diagram_versions", "diagram_shares"):
            cur.execute(f"SELECT COUNT(*) FROM {table}")
            counts[table] = cur.fetchone()[0]

        cur.execute(
            """
            SELECT
                MIN(octet_length(data::text)) AS min_bytes,
                ROUND(AVG(octet_length(data::text)))::BIGINT AS avg_bytes,
                MAX(octet_length(data::text)) AS max_bytes,
                COUNT(*) FILTER (WHERE is_public) AS public_count,
                COUNT(*) FILTER (WHERE diagram_type = 'UML') AS uml_count,
                COUNT(*) FILTER (WHERE diagram_type = 'ERD') AS erd_count
            FROM diagrams
            """
        )
        min_b, avg_b, max_b, public_cnt, uml_cnt, erd_cnt = cur.fetchone()

        if max_b is not None and max_b > MAX_DIAGRAM_BYTES:
            raise AssertionError(f"Found diagram exceeding 2 MB limit: {max_b} bytes")

        # Sample diagrams deterministically by id order
        cur.execute("SELECT id, title, diagram_type, data::text FROM diagrams ORDER BY id")
        all_rows = cur.fetchall()
        sample_rows = rng.sample(all_rows, min(sample_size, len(all_rows))) if all_rows else []

        for did, title, dtype, raw_json in sample_rows:
            if dtype not in ("UML", "ERD"):
                raise AssertionError(f"Invalid diagram_type={dtype} for diagram {did}")
            encoded = raw_json.encode("utf-8")
            if len(encoded) > MAX_DIAGRAM_BYTES:
                raise AssertionError(f"Diagram {did} exceeds 2 MB: {len(encoded)} bytes")
            parsed = json.loads(raw_json)
            if not isinstance(parsed, dict) or not isinstance(parsed.get("nodes"), list) or not isinstance(parsed.get("edges"), list):
                raise AssertionError(f"Diagram {did} violates DiagramData schema")
            if not title:
                raise AssertionError(f"Diagram {did} has empty title")

        # Sample diagram_versions
        cur.execute("SELECT id, diagram_id, version_number, data::text FROM diagram_versions ORDER BY id")
        all_versions = cur.fetchall()
        sample_versions = rng.sample(all_versions, min(sample_size, len(all_versions))) if all_versions else []
        for vid, did, vnum, raw_json in sample_versions:
            parsed = json.loads(raw_json)
            if not isinstance(parsed, dict) or not isinstance(parsed.get("nodes"), list) or not isinstance(parsed.get("edges"), list):
                raise AssertionError(f"Version {vid} of diagram {did} violates DiagramData schema")
            if vnum < 1:
                raise AssertionError(f"Invalid version_number={vnum} for version {vid}")

        # Verify share roles
        cur.execute("SELECT COUNT(*) FROM diagram_shares WHERE role NOT IN ('view', 'edit')")
        invalid_roles = cur.fetchone()[0]
        if invalid_roles > 0:
            raise AssertionError(f"Found {invalid_roles} diagram_shares with invalid role")

    return {
        "counts": counts,
        "diagramSizeBytes": {
            "min": int(min_b or 0),
            "avg": int(avg_b or 0),
            "max": int(max_b or 0),
        },
        "distribution": {
            "public": int(public_cnt or 0),
            "private": int(counts["diagrams"] - (public_cnt or 0)),
            "uml": int(uml_cnt or 0),
            "erd": int(erd_cnt or 0),
        },
        "verifiedSamples": {
            "diagrams": len(sample_rows),
            "versions": len(sample_versions),
        },
    }


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Deterministic realistic data generator for DiagramIO loadtest v2")
    parser.add_argument("--dsn", default=os.getenv("LOADTEST_DB_DSN", "postgresql://root:secretpassword@localhost:5432/diagram_app"))
    parser.add_argument("--seed", type=int, default=int(os.getenv("LOADTEST_SEED", "42")))
    parser.add_argument("--profile", choices=list(PROFILES.keys()), default=os.getenv("LOADTEST_PROFILE", "full"))
    parser.add_argument("--users", type=int, default=None, help="Override number of users")
    parser.add_argument("--diagrams", type=int, default=None, help="Override number of diagrams")
    parser.add_argument("--versions-per-diagram", type=int, default=None, help="Override versions per diagram")
    parser.add_argument("--hot-diagrams", type=int, default=None, help="Override number of hot diagrams")
    parser.add_argument("--min-kb", type=int, default=None, help="Minimum diagram payload size in KB")
    parser.add_argument("--max-kb", type=int, default=None, help="Maximum diagram payload size in KB")
    parser.add_argument("--truncate", action="store_true", help="Remove previously seeded lt_user_* data before seeding")
    parser.add_argument("--verify-only", action="store_true", help="Only run database verification without inserting")
    parser.add_argument(
        "--manifest",
        default=str(Path(__file__).resolve().parent / "seed-manifest.json"),
        help="Path to write deterministic seed manifest JSON for k6",
    )
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    cfg = dict(PROFILES[args.profile])
    if args.users is not None:
        cfg["users"] = args.users
    if args.diagrams is not None:
        cfg["diagrams"] = args.diagrams
    if args.versions_per_diagram is not None:
        cfg["versions_per_diagram"] = args.versions_per_diagram
    if args.hot_diagrams is not None:
        cfg["hot_diagrams"] = args.hot_diagrams
    if args.min_kb is not None:
        cfg["min_kb"] = args.min_kb
    if args.max_kb is not None:
        cfg["max_kb"] = args.max_kb

    rng = random.Random(args.seed)
    t0 = time.perf_counter()

    conn = psycopg2.connect(args.dsn)
    conn.autocommit = False

    try:
        if args.verify_only:
            verification = verify_seeded_data(conn, rng)
            print(json.dumps({"status": "verified", "verification": verification}, ensure_ascii=False, indent=2))
            return 0

        if args.truncate:
            with conn.cursor() as cur:
                cur.execute("DELETE FROM users WHERE username LIKE 'lt_user_%'")
            conn.commit()

        pool = PayloadTemplatePool(cfg["min_kb"], cfg["max_kb"])

        # 1. Users
        user_rows = []
        users_manifest = []
        for i in range(cfg["users"]):
            uid = det_uuid(rng)
            username = f"lt_user_{i:04d}"
            email = f"{username}@loadtest.diagramio.local"
            user_rows.append((uid, username, email, DEFAULT_PASSWORD_HASH))
            users_manifest.append({"id": uid, "username": username, "email": email, "password": DEFAULT_PASSWORD_PLAIN})

        with conn.cursor() as cur:
            execute_values(
                cur,
                """
                INSERT INTO users (id, username, email, password_hash)
                VALUES %s
                ON CONFLICT (username) DO NOTHING
                """,
                user_rows,
            )

        # Reload actual user IDs in case users already existed without --truncate
        with conn.cursor() as cur:
            cur.execute("SELECT id::text, username, email FROM users WHERE username LIKE 'lt_user_%' ORDER BY username")
            existing_users = cur.fetchall()
        users_manifest = [
            {"id": uid, "username": uname, "email": email, "password": DEFAULT_PASSWORD_PLAIN}
            for uid, uname, email in existing_users
        ]
        if not users_manifest:
            raise RuntimeError("No loadtest users available after insertion")

        # 2. Diagrams, Versions, and Shares
        diagram_batch = []
        version_batch = []
        share_batch = []

        hot_diagrams_manifest = []
        public_diagram_ids = []
        versioned_diagrams_manifest = []

        hot_count = min(cfg["hot_diagrams"], cfg["diagrams"])
        batch_flush_size = 50

        def flush_batches() -> None:
            with conn.cursor() as cur:
                if diagram_batch:
                    execute_values(
                        cur,
                        """
                        INSERT INTO diagrams (id, title, diagram_type, data, version, is_public, owner_id, updated_by)
                        VALUES %s
                        """,
                        diagram_batch,
                        template="(%s, %s, %s, %s::jsonb, %s, %s, %s, %s)",
                    )
                    diagram_batch.clear()
                if version_batch:
                    execute_values(
                        cur,
                        """
                        INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by)
                        VALUES %s
                        """,
                        version_batch,
                        template="(%s, %s, %s, %s::jsonb, %s, %s)",
                    )
                    version_batch.clear()
                if share_batch:
                    execute_values(
                        cur,
                        """
                        INSERT INTO diagram_shares (id, diagram_id, share_token, role)
                        VALUES %s
                        """,
                        share_batch,
                    )
                    share_batch.clear()

        for i in range(cfg["diagrams"]):
            did = det_uuid(rng)
            owner = users_manifest[i % len(users_manifest)]
            dtype = "UML" if i % 2 == 0 else "ERD"
            is_public = (i % 4 == 0)
            base_title = VIETNAMESE_TITLES[i % len(VIETNAMESE_TITLES)] if i % 2 == 0 else ASCII_TITLES[i % len(ASCII_TITLES)]
            title = f"{base_title} #{i:04d}"
            bucket_kb = choose_bucket_kb(rng, pool.buckets)
            current_version = cfg["versions_per_diagram"] + 1
            data_json = pool.render(dtype, bucket_kb, f"diag-{i:04d}-cur", title)

            diagram_batch.append((did, title, dtype, data_json, current_version, is_public, owner["id"], owner["id"]))
            if is_public:
                public_diagram_ids.append(did)

            version_ids = []
            for v in range(1, cfg["versions_per_diagram"] + 1):
                vid = det_uuid(rng)
                v_json = pool.render(dtype, min(bucket_kb, pool.buckets[min(1, len(pool.buckets) - 1)]), f"diag-{i:04d}-v{v}", f"{title} v{v}")
                note = f"Snapshot v{v} - seed {args.seed}"
                version_batch.append((vid, did, v, v_json, note, owner["id"]))
                version_ids.append(vid)

            view_token = None
            edit_token = None
            # Every hot diagram and every 3rd diagram gets both view & edit share links
            if i < hot_count or i % 3 == 0:
                view_token = det_share_token(rng, did, "view", i)
                share_batch.append((det_uuid(rng), did, view_token, "view"))
                edit_token = det_share_token(rng, did, "edit", i)
                share_batch.append((det_uuid(rng), did, edit_token, "edit"))

            if i < hot_count:
                hot_diagrams_manifest.append(
                    {
                        "id": did,
                        "title": title,
                        "diagramType": dtype,
                        "isPublic": is_public,
                        "ownerEmail": owner["email"],
                        "version": current_version,
                        "bucketKb": bucket_kb,
                        "viewToken": view_token,
                        "editToken": edit_token,
                        "versionIds": version_ids,
                    }
                )

            if len(versioned_diagrams_manifest) < 100 and version_ids:
                versioned_diagrams_manifest.append(
                    {
                        "id": did,
                        "ownerEmail": owner["email"],
                        "viewToken": view_token,
                        "versionIds": version_ids,
                    }
                )

            if len(diagram_batch) >= batch_flush_size:
                flush_batches()

        flush_batches()
        conn.commit()

        verification = verify_seeded_data(conn, random.Random(args.seed + 1))
        elapsed = round(time.perf_counter() - t0, 2)

        manifest = {
            "seed": args.seed,
            "profile": args.profile,
            "generatedAtSeconds": elapsed,
            "defaultPassword": DEFAULT_PASSWORD_PLAIN,
            "users": users_manifest,
            "hotDiagrams": hot_diagrams_manifest,
            "publicDiagramIds": public_diagram_ids[:200],
            "versionedDiagrams": versioned_diagrams_manifest,
            "searchKeywords": SEARCH_KEYWORDS,
            "verification": verification,
        }

        manifest_path = Path(args.manifest)
        manifest_path.parent.mkdir(parents=True, exist_ok=True)
        manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

        print(
            json.dumps(
                {
                    "status": "ok",
                    "seed": args.seed,
                    "profile": args.profile,
                    "elapsedSeconds": elapsed,
                    "manifestPath": str(manifest_path),
                    "verification": verification,
                },
                ensure_ascii=False,
                indent=2,
            )
        )
        return 0
    except Exception:
        conn.rollback()
        raise
    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())
