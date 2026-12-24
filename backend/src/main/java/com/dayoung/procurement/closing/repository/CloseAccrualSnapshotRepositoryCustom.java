package com.dayoung.procurement.closing.repository;

import com.dayoung.procurement.closing.domain.CloseAccrualSnapshot;
import java.util.List;

public interface CloseAccrualSnapshotRepositoryCustom {

	/** 저장한 엔티티의 ID는 채우지 않는다. 필요하면 다시 조회한다. */
	void insertAll(List<CloseAccrualSnapshot> snapshots);
}
