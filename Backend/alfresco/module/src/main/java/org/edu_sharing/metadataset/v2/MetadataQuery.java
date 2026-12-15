package org.edu_sharing.metadataset.v2;


import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.SerializationUtils;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class MetadataQuery extends MetadataQueryBase implements Serializable {
	protected String id;
	protected String join;
	protected Boolean applyBasequery;
	/**
	 * function score for elastic/dsl
	 */
	@Getter
	protected List <MetadataQueryFunction> functions = new ArrayList<>();
	protected boolean basequeryAsFilter = true;
	private List<MetadataQueryParameter> parameters;
	private List<SpecialFilter> specialFilter = new ArrayList<>();

	public MetadataQuery(){}

	public void setApplyBasequery(Boolean applyBasequery) {
		this.applyBasequery = applyBasequery;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getJoin() {
		return join;
	}

	public void setJoin(String join) {
		this.join = join;
	}

	public List<MetadataQueryParameter> getParameters() {
		return parameters;
	}

	public void setParameters(List<MetadataQueryParameter> parameters) {
		this.parameters = parameters;
	}
	@Override
	public boolean equals(Object obj) {
		if(obj instanceof MetadataQuery){
			MetadataQuery other=(MetadataQuery)obj;
			return (other.id.equals(id));
		}
		return super.equals(obj);
	}

	public MetadataQueryParameter findParameterByName(String name) {
		for(MetadataQueryParameter parameter : getParameters()){
			if(parameter.getName().equals(name))
				return parameter;
		}
		return null;
	}

	public void overrideWith(MetadataQuery query) {
		if(query.applyBasequery!=null)
			this.applyBasequery=query.applyBasequery;
		// the reader always sets a (possibly empty) map, an override without own <basequery> must keep the inherited one
		if(query.basequery!=null && !query.basequery.isEmpty())
			this.basequery=query.basequery;
		if(query.conditions!=null && !query.conditions.isEmpty())
			this.conditions=query.conditions;
		if(query.join!=null)
			this.join=query.join;
		if(!query.specialFilter.isEmpty())
			this.specialFilter=query.specialFilter;

		if(query.getBasequeryAsFilter() != this.getBasequeryAsFilter()){
			this.setBasequeryAsFilter(query.getBasequeryAsFilter());
		}

		for(MetadataQueryParameter param : query.parameters) {
			if(parameters.contains(param)) {
				parameters.remove(param);
				parameters.add(param);
			}
			else {
				parameters.add(param);
			}
		}
	}

	public MetadataQuery copy() {
		return SerializationUtils.clone(this);
	}
	public boolean isApplyBasequery() {
		if(applyBasequery==null)
			return true;

		return applyBasequery;
	}

	public void setBasequeryAsFilter(boolean basequeryAsFilter) {
		this.basequeryAsFilter = basequeryAsFilter;
	}

	public boolean getBasequeryAsFilter() {
		return basequeryAsFilter;
	}

	public void addSpecialFilter(SpecialFilter filter) {
		specialFilter.add(filter);
	}

	public List<SpecialFilter> getSpecialFilter() {
		return specialFilter;
	}

	public enum SpecialFilter {
		exclude_system_folder,
		exclude_sites_folder,
		exclude_people_folder,
	}

	@Getter
	@Setter
	public static class MetadataQueryFunction implements Serializable {
		private String filter;
		private double weight;
	}
}
