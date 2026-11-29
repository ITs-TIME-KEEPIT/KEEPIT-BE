"""Calculate a reproducible USD baseline from the captured AWS Price List response."""

import json
from decimal import Decimal
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
prices = json.loads((ROOT / "review/pricing-seoul.json").read_text(encoding="utf-8-sig"))


def price(item, description=None):
    matches = {
        Decimal(row["USD"])
        for row in prices
        if row["Item"] == item
        and row["Begin"] == "0"
        and (description is None or description in row["Description"])
    }
    if len(matches) != 1:
        raise ValueError(f"Expected one starting unit rate for {item}: {matches}")
    return matches.pop()


hours = Decimal(730)
# 이전 구성(EC2 t3.micro + RDS db.t4g.micro)의 2026-11-17 기준 합계. 비교용으로만 표시한다.
previous_total = Decimal("36.26")
# EC2 한 대에서 Spring Boot와 MySQL 컨테이너를 함께 실행하는 구성의 고정 사용량 항목.
rows = [
    ("EC2 t3.small", f"$ {price('EC2 t3.small')}/hour × 730", price("EC2 t3.small") * hours),
    ("EC2 루트 gp3 20 GiB", f"$ {price('EBS gp3')}/GiB-month × 20", price("EBS gp3") * 20),
    ("MySQL 데이터 gp3 10 GiB", f"$ {price('EBS gp3')}/GiB-month × 10", price("EBS gp3") * 10),
    ("MySQL 스냅샷 예시: 7개 합계 5 GB 저장", f"$ {price('EBS Snapshot')}/GB-month × 5", price("EBS Snapshot") * 5),
    ("Elastic IP 1개 (EC2 연결)", "$0.005/hour × 730", Decimal("0.005") * hours),
    ("S3 Standard example: 1 GB stored", f"$ {price('S3 Standard')}/GB-month × 1", price("S3 Standard")),
]
lines = [
    "# 서울 개발 환경 예상 비용",
    "",
    "조회 기준: 2026-11-17(EBS gp3·S3), 2026-11-28(EC2 t3.small·EBS 스냅샷). USD, 월 730시간, On-Demand, 세금·크레딧 차감 전.",
    "구성: EC2 1대에서 Spring Boot와 MySQL 8.4 컨테이너를 함께 실행합니다. RDS는 사용하지 않습니다.",
    "EBS·스냅샷·S3 단가는 AWS Price List API, t3.small 단가는 AWS 요금 페이지가 쓰는 공개 서울 리전 데이터(같은 SKU 체계)를 사용했습니다.",
    "공인 IPv4(Elastic IP 포함) 단가는 아래 공식 요금 페이지에서 확인했습니다. Elastic IP는 EC2에 연결하지 않고 보유만 해도 같은 요금이 나갑니다.",
    "",
    "| 항목 | 계산 기준 | 월 USD |",
    "| --- | --- | ---: |",
]
lines.extend(f"| {name} | {basis} | ${cost:.4f} |" for name, basis, cost in rows)
total = sum((cost for _, _, cost in rows), Decimal(0))
lines += [
    f"| **기본 합계** | **S3 1GB·스냅샷 5GB 가정** | **${total:.2f}** |",
    "",
    f"이전 구성(EC2 t3.micro + RDS db.t4g.micro) ${previous_total:.2f} 대비 월 ${previous_total - total:.2f} 감소합니다.",
    "",
    "기본 합계는 비용 상한이 아닙니다. 크레딧 적용 여부·잔액·만료일은 이 조회로 확인하지 않았습니다.",
    "인터넷 송신, S3/API 요청, AZ 간 데이터 전송, 추가 로그·백업·스냅샷·비밀값 요청 요금은 별도입니다.",
    "DLM 일일 스냅샷(7개 보관)은 할당 용량(10 GiB)이 아니라 실제로 쓴 블록과 이후 변경분만 저장해 과금합니다. 첫 스냅샷이 사용 중인 블록 전체, 이후 6개가 하루 변경분이므로 개발 DB 규모를 합계 5 GB로 가정했습니다. DB가 커지거나 변경이 많으면 GB당 $0.05씩 늘어납니다.",
    "EC2는 standard CPU credit 모드여서 크레딧 소진 시 성능이 제한되고 추가 CPU credit 요금은 없습니다.",
    "S3는 예약 용량·최소 인스턴스가 없으며 실제 저장량·버전·요청·전송량으로 과금합니다.",
    "S3의 삭제된 파일도 이전 버전은 최대 7일간 보관되어 용량에 포함됩니다.",
    "기존 RDS를 삭제할 때 남는 최종 스냅샷 `keepit-dev-final`은 직접 지울 때까지 별도로 과금됩니다.",
    "",
    "단가 원본: [pricing-seoul.json](pricing-seoul.json)",
    "재계산: 저장소 루트에서 `python infra/scripts/estimate_cost.py`",
    "",
    "- [EC2](https://aws.amazon.com/ec2/pricing/on-demand/)",
    "- [EBS](https://aws.amazon.com/ebs/pricing/)",
    "- [S3](https://aws.amazon.com/s3/pricing/)",
    "- [Public IPv4](https://aws.amazon.com/vpc/pricing/)",
]
(ROOT / "review/cost-estimate.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"Seoul baseline, 730h, S3 1 GB: USD {total:.2f}/month before tax and credits")
