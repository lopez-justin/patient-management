package com.patientmanagement.authservice.mapper;

import com.patientmanagement.authservice.dto.UserResponse;
import com.patientmanagement.authservice.entity.UserEntity;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.ERROR
)
public interface UserMapper {

    UserResponse toResponse(UserEntity entity);
}
