package org.edu_sharing.repository.server.jobs.quartz;

import com.google.gson.Gson;
import org.alfresco.repo.cache.SimpleCache;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.repo.security.authentication.InMemoryTicketComponentImpl;
import org.alfresco.service.cmr.security.AuthorityType;
import org.apache.log4j.Logger;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.jobs.quartz.annotation.JobDescription;
import org.edu_sharing.restservices.DAOException;
import org.edu_sharing.restservices.PersonDao;
import org.edu_sharing.restservices.RepositoryDao;
import org.edu_sharing.service.authority.AuthorityServiceFactory;
import org.edu_sharing.service.lifecycle.PersonDeleteOptions;
import org.edu_sharing.service.lifecycle.PersonLifecycleService;
import org.edu_sharing.service.lifecycle.PersonReport;
import org.edu_sharing.service.search.SearchServiceFactory;
import org.edu_sharing.service.search.model.SearchResult;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@JobDescription(description = "Base class to automatically delete persons which are marked for deletion (this job class must be overridden to use it)")
public abstract class DeletePersonWithPolicyAbstract extends AbstractInterruptableJob{

	protected Logger logger = Logger.getLogger(DeletePersonWithPolicyAbstract.class);

	@Override
	public void executeInterruptable(JobExecutionContext context) throws JobExecutionException {
		AuthenticationUtil.runAsSystem(() -> {
			Map<String, String> properties = new HashMap<>();
			properties.put(
					CCConstants.getValidLocalName(CCConstants.CM_PROP_PERSON_ESPERSONSTATUS),
					PersonLifecycleService.PersonStatus.todelete.name());
			try {
				SearchResult<String> authorities = SearchServiceFactory.getLocalService().findAuthorities(
						AuthorityType.USER,
						"*",
						true,
						0,
						Integer.MAX_VALUE,
						null,
						properties
				);
				List<String> toDelete = authorities.getData().stream().filter((a) ->
						// security check
						PersonLifecycleService.PersonStatus.todelete.name().equals(
								AuthorityServiceFactory.getLocalService().getAuthorityProperty(
										a, CCConstants.CM_PROP_PERSON_ESPERSONSTATUS
								)
						)
				).collect(Collectors.toList());
				logger.info(toDelete.size() + " persons are waiting for deletion");
				if (toDelete.isEmpty()) {
					return null;
				}
				// one service instance and one ticket scan for the whole run, instead of one scan per deleted person
				PersonLifecycleService personLifecycleService = new PersonLifecycleService();
				personLifecycleService.setTicketIdsByUser(getTicketIdsByUser(new HashSet<>(toDelete)));
				try {
					int processed = 0;
					for (String a : toDelete) {
						if (isInterrupted()) {
							logger.info("Job interrupted, stopping after " + processed + " of " + toDelete.size() + " persons");
							break;
						}
						processed++;
						try {
							PersonDao personDao = PersonDao.getPerson(RepositoryDao.getHomeRepository(), a);
							PersonDeleteOptions options = shouldDelete(personDao);
							if (options == null) {
								logger.info("No delete configuration for authority " + a + ", won't delete");
								continue;
							}
							PersonReport results = personLifecycleService.deletePersons(
									Collections.singletonList(a),
									options
							);
							logger.info("Deleted person " + a + ", " +
									new Gson().toJson(results.results.get(0))
							);
						} catch (Exception e) {
							logger.error(e.getMessage(), e);
						}
					}
				} finally {
					// the collected tickets are only valid for this run
					personLifecycleService.setTicketIdsByUser(null);
				}

			} catch (Exception e) {
				logger.error(e.getMessage(), e);
			}
			return null;
		});
	}

	/**
	 * Scan the ticketsCache once and collect the ticket ids of the given users (a user can have several tickets).
	 */
	@SuppressWarnings("unchecked")
	private Map<String, List<String>> getTicketIdsByUser(Set<String> userNames) throws ReflectiveOperationException {
		long start = System.currentTimeMillis();
		SimpleCache<String, Object> ticketsCache = AlfAppContextGate.getApplicationContext().getBean("ticketsCache", SimpleCache.class);
		// protected in InMemoryTicketComponentImpl.Ticket
		Method getUserName = InMemoryTicketComponentImpl.Ticket.class.getDeclaredMethod("getUserName");
		getUserName.setAccessible(true);
		Map<String, List<String>> result = new HashMap<>();
		int scanned = 0;
		for (String ticketId : ticketsCache.getKeys()) {
			if (isInterrupted()) {
				// the loop over the persons stops right after the scan
				break;
			}
			scanned++;
			Object ticket = ticketsCache.get(ticketId);
			// getKeys() might return keys of already removed entries
			if (ticket instanceof InMemoryTicketComponentImpl.Ticket) {
				String userName = (String) getUserName.invoke(ticket);
				if (userNames.contains(userName)) {
					result.computeIfAbsent(userName, k -> new ArrayList<>()).add(ticketId);
				}
			}
		}
		logger.info("scanned " + scanned + " tickets in " + (System.currentTimeMillis() - start) + "ms, " +
				result.size() + " of " + userNames.size() + " persons to delete have tickets");
		return result;
	}

	/**
	 * override this method
	 * return the delete config for the given user
	 * or return null. In this case, the user won't be deleted
	 * @param personDao
	 * @return
	 */
	protected abstract PersonDeleteOptions shouldDelete(PersonDao personDao);

	public void run() {

	}
	
	@Override
	public Class[] getJobClasses() {
		// TODO Auto-generated method stub
		return allJobs;
	}
}
