package com.dayoung.procurement.benchmark;

import com.dayoung.procurement.closing.repository.CloseAccrualSnapshotRepository;
import com.dayoung.procurement.closing.repository.CloseHoldSnapshotRepository;
import com.dayoung.procurement.ledger.repository.AccrualEntryRepository;
import com.dayoung.procurement.matching.repository.MatchResultRepository;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/** 운영 코드를 고치지 않고 구간별 시간을 재기 위해 마감이 쓰는 리포지토리만 감싼다. */
@Component
class RepositoryTimer implements BeanPostProcessor {

	private final Map<String, Long> elapsedNanos = new HashMap<>();

	@Override
	public Object postProcessAfterInitialization(Object bean, String beanName) {
		if (bean instanceof AccrualEntryRepository) {
			return timed(bean, AccrualEntryRepository.class);
		}
		if (bean instanceof CloseAccrualSnapshotRepository) {
			return timed(bean, CloseAccrualSnapshotRepository.class);
		}
		if (bean instanceof MatchResultRepository) {
			return timed(bean, MatchResultRepository.class);
		}
		if (bean instanceof CloseHoldSnapshotRepository) {
			return timed(bean, CloseHoldSnapshotRepository.class);
		}
		return bean;
	}

	void reset() {
		elapsedNanos.clear();
	}

	double millis(String key) {
		return elapsedNanos.getOrDefault(key, 0L) / 1_000_000.0;
	}

	private Object timed(Object target, Class<?> repositoryType) {
		return Proxy.newProxyInstance(
				repositoryType.getClassLoader(),
				new Class<?>[]{repositoryType},
				(proxy, method, args) -> {
					long startedAt = System.nanoTime();
					try {
						return method.invoke(target, args);
					} catch (InvocationTargetException exception) {
						throw exception.getCause();
					} finally {
						String key = repositoryType.getSimpleName() + "." + method.getName();
						elapsedNanos.merge(key, System.nanoTime() - startedAt, Long::sum);
					}
				}
		);
	}
}
